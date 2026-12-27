#include "profile_services.h"

#include <cstdio>
#include <limits>
#include <memory>
#include <set>
#include <utility>
#include <vector>

#include "include/cef_values.h"
#include "include/wrapper/cef_closure_task.h"
#include "include/cef_task.h"
#include "include/base/cef_callback.h"
#include "include/base/cef_bind.h"

#if defined(VLX_CEF_PATCHED)

#include "include/cef_autofill_store.h"
#include "include/cef_extension_manager.h"
#include "include/cef_parser.h"
#include "include/cef_spell_checker.h"

namespace vlx {
namespace {

// A key-value map record is encoded as I32 field count + (key, value) pairs; all values are strings.
void WriteRecord(BodyWriter& writer, CefRefPtr<CefDictionaryValue> record) {
  CefDictionaryValue::KeyList keys;
  if (!record || !record->GetKeys(keys)) {
    writer.I32(0);
    return;
  }
  writer.I32(int32_t(keys.size()));
  for (const CefString& key : keys) {
    writer.Str(key.ToString());
    switch (record->GetType(key)) {
      case VTYPE_BOOL:
        writer.Str(record->GetBool(key) ? "true" : "false");
        break;
      case VTYPE_INT:
        writer.Str(std::to_string(record->GetInt(key)));
        break;
      case VTYPE_DOUBLE:
        writer.Str(std::to_string(record->GetDouble(key)));
        break;
      default:
        writer.Str(record->GetString(key).ToString());
        break;
    }
  }
}

std::vector<uint8_t> EncodeRecords(CefRefPtr<CefListValue> list) {
  BodyWriter writer;
  const size_t count = list ? list->GetSize() : 0;
  writer.I32(int32_t(count));
  for (size_t i = 0; i < count; ++i) {
    WriteRecord(writer, list->GetDictionary(i));
  }
  return writer.Take();
}

void SendRecords(ControlChannel* channel,
                 uint32_t request_id,
                 CefRefPtr<CefListValue> list) {
  channel->Send(Message{msg::kRecordsResult, request_id, EncodeRecords(list)});
}

void SendStrings(ControlChannel* channel,
                 uint32_t request_id,
                 const std::vector<CefString>& values) {
  BodyWriter writer;
  writer.I32(int32_t(values.size()));
  for (const CefString& value : values) {
    writer.Str(value.ToString());
  }
  channel->Send(Message{msg::kStringsResult, request_id, writer.Take()});
}

void SendBool(ControlChannel* channel, uint32_t request_id, bool value) {
  channel->Send(Message{msg::kBoolResult, request_id,
                        BodyWriter().U8(value ? 1 : 0).Take()});
}

// Record passed from Java: I32 field count + (key, value) pairs. Integer and boolean
// fields are restored by key name because CEF dictionaries are typed and reject string-only values.
CefRefPtr<CefDictionaryValue> ReadRecord(BodyReader& reader) {
  CefRefPtr<CefDictionaryValue> dict = CefDictionaryValue::Create();
  const int32_t count = reader.I32();
  for (int32_t i = 0; i < count && reader.ok(); ++i) {
    const std::string key = reader.Str();
    const std::string value = reader.Str();
    if (key == "expiration_month" || key == "expiration_year") {
      dict->SetInt(key, std::atoi(value.c_str()));
    } else if (key == "blocked") {
      dict->SetBool(key, value == "true");
    } else {
      dict->SetString(key, value);
    }
  }
  return dict;
}

// Obtain the request context from the current browser. All three services are scoped per profile.
CefRefPtr<CefRequestContext> ContextOf(CefRefPtr<CefBrowser> browser) {
  return browser ? browser->GetHost()->GetRequestContext() : nullptr;
}

// Whether autofill is enabled maps to two Chromium preferences: addresses and credit cards.
// Both are standard Chromium preferences and work via CEF's built-in preference API without patches.
constexpr const char* kAutofillProfilePref = "autofill.profile_enabled";
constexpr const char* kAutofillCardPref = "autofill.credit_card_enabled";

bool ReadBoolPref(CefRefPtr<CefRequestContext> context, const char* name) {
  if (!context || !context->HasPreference(name)) {
    return false;
  }
  CefRefPtr<CefValue> value = context->GetPreference(name);
  return value && value->GetType() == VTYPE_BOOL && value->GetBool();
}

bool WriteBoolPref(CefRefPtr<CefRequestContext> context,
                   const char* name,
                   bool enabled,
                   std::string* error) {
  if (!context || !context->HasPreference(name)) {
    *error = std::string("Preference ") + name + " is not available in this Chromium version";
    return false;
  }
  if (!context->CanSetPreference(name)) {
    *error = std::string("Preference ") + name + " cannot be modified";
    return false;
  }
  CefRefPtr<CefValue> value = CefValue::Create();
  value->SetBool(enabled);
  CefString message;
  if (!context->SetPreference(name, value, message)) {
    *error = std::string("Failed to set ") + name + ": " + message.ToString();
    return false;
  }
  return true;
}

// Password lists are returned asynchronously; this sink converts the result into a RECORDS_RESULT.
class PasswordRecordsSink : public CefPasswordRecordsCallback {
 public:
  PasswordRecordsSink(ControlChannel::ReplyHandle reply, bool query_result_v2)
      : reply_(std::move(reply)), query_result_v2_(query_result_v2) {}

  void OnPasswordRecords(CefRefPtr<CefListValue> records) override {
    if (handled_) return;
    handled_ = true;
    if (!records) {
      reply_.Error(query_result_v2_ ? "Password store backend unavailable or query failed"
                                   : "Legacy engine password query returned an invalid record list");
      return;
    }
    reply_.Send(msg::kRecordsResult, EncodeRecords(records));
  }

 private:
  const ControlChannel::ReplyHandle reply_;
  const bool query_result_v2_;
  // The callback contract is UI-thread only, including synchronous delivery.
  bool handled_ = false;

  IMPLEMENT_REFCOUNTING(PasswordRecordsSink);
  DISALLOW_COPY_AND_ASSIGN(PasswordRecordsSink);
};

#if defined(VLX_CEF_AUTOFILL_MUTATION_RESULT_VERSION) && \
    VLX_CEF_AUTOFILL_MUTATION_RESULT_VERSION >= 1
// Only the matching new ABI provides per-request backend completion. A shared
// batch aggregates exact-URL removals without changing the original reqId.
class PasswordMutationBatch {
 public:
  PasswordMutationBatch(ControlChannel::ReplyHandle reply,
                        size_t count,
                        bool bool_result)
      : reply_(std::move(reply)), remaining_(count), bool_result_(bool_result) {}

  void Complete(bool success) {
    if (!remaining_) return;
    succeeded_ = succeeded_ && success;
    if (--remaining_) return;
    if (!succeeded_) {
      reply_.Error("Password store mutation did not complete or backend failed");
    } else if (bool_result_) {
      reply_.Send(msg::kBoolResult, BodyWriter().U8(1).Take());
    } else {
      reply_.Ok();
    }
  }

 private:
  const ControlChannel::ReplyHandle reply_;
  size_t remaining_;
  const bool bool_result_;
  bool succeeded_ = true;
};

class PasswordMutationSink : public CefPasswordMutationCallback {
 public:
  explicit PasswordMutationSink(std::shared_ptr<PasswordMutationBatch> batch)
      : batch_(std::move(batch)) {}

  void OnComplete(bool success) override {
    if (handled_) return;
    handled_ = true;
    batch_->Complete(success);
  }

 private:
  const std::shared_ptr<PasswordMutationBatch> batch_;
  bool handled_ = false;

  IMPLEMENT_REFCOUNTING(PasswordMutationSink);
  DISALLOW_COPY_AND_ASSIGN(PasswordMutationSink);
};

CefRefPtr<CefPasswordMutationCallback> MutationSink(
    ControlChannel::ReplyHandle reply, bool bool_result) {
  return new PasswordMutationSink(std::make_shared<PasswordMutationBatch>(
      std::move(reply), 1, bool_result));
}
#endif

// CEF returns a normalized origin containing scheme, host, and port (no path or userinfo).
// Accept only HTTP(S) so non-standard URLs with empty origins are not treated as same-origin.
std::string HttpOrigin(const CefString& url) {
  CefURLParts parts;
  if (!CefParseURL(url, parts)) {
    return {};
  }
  const std::string scheme = CefString(&parts.scheme).ToString();
  if (scheme != "http" && scheme != "https") {
    return {};
  }
  return CefString(&parts.origin).ToString();
}

// The legacy patch's RemovePasswordRecordsByUrl matches exact URLs only. Filter all records
// by origin first and remove each matching full URL, covering different paths and blocklist entries.
class PasswordOriginRemovalSink : public CefPasswordRecordsCallback {
 public:
  PasswordOriginRemovalSink(ControlChannel::ReplyHandle reply,
                            CefRefPtr<CefBrowser> browser,
                            CefRefPtr<CefAutofillStore> store,
                            std::string origin,
                            bool query_result_v2,
                            bool mutation_result_v1)
      : reply_(std::move(reply)),
        browser_(std::move(browser)),
        store_(std::move(store)),
        origin_(std::move(origin)),
        query_result_v2_(query_result_v2),
        mutation_result_v1_(mutation_result_v1) {}

  void OnPasswordRecords(CefRefPtr<CefListValue> records) override {
    if (handled_) return;
    handled_ = true;
    // OnBeforeClose and this callback run on the same CEF UI sequence. Do not
    // start new deletion work through a store belonging to a closed Browser.
    if (!reply_.IsActive() || !browser_ || !browser_->IsValid()) {
      reply_.Cancel();
      return;
    }
    if (!records) {
      reply_.Error(query_result_v2_ ? "Password store backend unavailable or query failed"
                                   : "Legacy engine password query returned an invalid record list");
      return;
    }
    std::set<std::string> urls;
    for (size_t i = 0; i < records->GetSize(); ++i) {
      CefRefPtr<CefDictionaryValue> record = records->GetDictionary(i);
      if (!record) {
        continue;
      }
      const CefString url = record->GetString("url");
      if (HttpOrigin(url) == origin_) {
        urls.insert(url.ToString());
      }
    }
#if defined(VLX_CEF_AUTOFILL_MUTATION_RESULT_VERSION) && \
    VLX_CEF_AUTOFILL_MUTATION_RESULT_VERSION >= 1
    if (mutation_result_v1_) {
      if (urls.empty()) {
        reply_.Ok();  // A successful query found no matching rows.
        return;
      }
      auto batch = std::make_shared<PasswordMutationBatch>(reply_, urls.size(), false);
      for (const std::string& url : urls) {
        if (!reply_.IsActive() || !browser_->IsValid()) {
          batch->Complete(false);
          continue;
        }
        store_->RemovePasswordRecordsByUrlAsync(url, new PasswordMutationSink(batch));
      }
      return;
    }
#endif
    for (const std::string& url : urls) {
      // Eligibility is a snapshot, not an atomic backend transaction guard.
      // Already queued deletions are not rolled back by a disconnect.
      if (!reply_.IsActive()) {
        reply_.Cancel();
        return;
      }
      store_->RemovePasswordRecordsByUrl(url);
    }
    // The legacy patch has no deletion completion callback. OK only indicates that filtering
    // finished and removal requests were queued, not that disk writes finished. Only the v2
    // library distinguishes a query error from a successful empty list.
    reply_.Ok();
  }

 private:
  const ControlChannel::ReplyHandle reply_;
  CefRefPtr<CefBrowser> browser_;
  CefRefPtr<CefAutofillStore> store_;
  const std::string origin_;
  const bool query_result_v2_;
  [[maybe_unused]] const bool mutation_result_v1_;
  bool handled_ = false;

  IMPLEMENT_REFCOUNTING(PasswordOriginRemovalSink);
  DISALLOW_COPY_AND_ASSIGN(PasswordOriginRemovalSink);
};

// Extension installation is asynchronous; returns a single record with success / id / error.
class ExtensionInstallSink : public CefExtensionInstallCallback {
 public:
  ExtensionInstallSink(ControlChannel* channel, uint32_t request_id)
      : channel_(channel), request_id_(request_id) {}

  void OnExtensionInstalled(bool success,
                            const CefString& extension_id,
                            const CefString& error) override {
    CefRefPtr<CefDictionaryValue> record = CefDictionaryValue::Create();
    record->SetBool("success", success);
    record->SetString("id", extension_id);
    record->SetString("error", error);
    CefRefPtr<CefListValue> list = CefListValue::Create();
    list->SetDictionary(0, record);
    SendRecords(channel_, request_id_, list);
  }

 private:
  ControlChannel* channel_;
  const uint32_t request_id_;

  IMPLEMENT_REFCOUNTING(ExtensionInstallSink);
  DISALLOW_COPY_AND_ASSIGN(ExtensionInstallSink);
};

}  // namespace

// ---------------------------------------------------------------- Spell Check

void SpellCheckService::Handle(CefRefPtr<CefBrowser> browser,
                               const Message& message) {
  BodyReader reader(message.body);
  const uint8_t op = reader.U8();

  // The first two operations act directly on the browser rather than the request context --
  // CEF already provides both methods out of the box.
  if (op == 10 || op == 11) {
    const std::string word = reader.Str();
    if (!reader.ok() || !browser) {
      channel_->SendError(message.request_id, "Incomplete parameters or browser not created yet");
      return;
    }
    if (op == 10) {
      browser->GetHost()->ReplaceMisspelling(word);
    } else {
      browser->GetHost()->AddWordToDictionary(word);
    }
    channel_->SendOk(message.request_id);
    return;
  }

  CefRefPtr<CefRequestContext> context = ContextOf(browser);
  if (!context) {
    channel_->SendError(message.request_id, "Browser profile context is unavailable");
    return;
  }
  CefRefPtr<CefSpellChecker> checker =
      CefSpellChecker::GetForContext(context);
  if (!checker) {
    channel_->SendError(message.request_id, "This CEF build does not include the spell checker interface");
    return;
  }

  switch (op) {
    case 0:
      SendBool(channel_, message.request_id, checker->IsEnabled());
      return;
    case 1: {
      const uint8_t enabled = reader.U8();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
      checker->SetEnabled(enabled != 0);
      channel_->SendOk(message.request_id);
      return;
    }
    case 2: {
      std::vector<CefString> languages;
      checker->GetLanguages(languages);
      SendStrings(channel_, message.request_id, languages);
      return;
    }
    case 3:
    case 4:
    case 6:
    case 7:
    case 8: {
      const std::string value = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
      bool result = false;
      if (op == 3) {
        result = checker->AddLanguage(value);
      } else if (op == 4) {
#if defined(__APPLE__)
        // On macOS the contract is a no-op; V1 bool reports that no language was removed.
        // Neither profile preferences nor OS spell-check settings are modified.
        result = false;
#else
        result = checker->RemoveLanguage(value);
#endif
      } else if (op == 6) {
        result = checker->AddCustomWord(value);
      } else if (op == 7) {
        result = checker->RemoveCustomWord(value);
      } else {
        result = checker->HasCustomWord(value);
      }
      SendBool(channel_, message.request_id, result);
      return;
    }
    case 5: {
      std::vector<CefString> words;
      checker->GetCustomWords(words);
      SendStrings(channel_, message.request_id, words);
      return;
    }
    case 9:
      SendBool(channel_, message.request_id,
               checker->IsCustomDictionaryLoaded());
      return;
    case 12: {
      const std::string word = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
      std::vector<CefString> suggestions;
      checker->GetSuggestions(word, suggestions);
      SendStrings(channel_, message.request_id, suggestions);
      return;
    }
    default:
      channel_->SendError(message.request_id,
                          "Unknown spell check op " + std::to_string(op));
      return;
  }
}

// ---------------------------------------------------------------- Autofill

#if defined(VLX_CEF_AUTOFILL_DATA_LOADED)
namespace {
// Timeout and poll interval while waiting for autofill data to load. Once the timeout
// expires, proceed with reading (likely the profile genuinely has no database) instead
// of hanging the request indefinitely.
constexpr int64_t kDataLoadWaitMs = 10000;
constexpr int64_t kDataLoadPollMs = 50;
}  // namespace
#endif

void AutofillService::HandleWhenLoaded(AutofillService* self, CefRefPtr<CefBrowser> browser,
                                       Message message, ControlChannel::ReplyOwner owner,
                                       int64_t waited_ms) {
  if (!owner.IsActive()) return;   // Browser or profile has closed; discard this request.
#if defined(VLX_CEF_AUTOFILL_DATA_LOADED)
  CefRefPtr<CefRequestContext> context = self->ContextFor(browser);
  CefRefPtr<CefAutofillStore> store = context ? CefAutofillStore::GetForContext(context) : nullptr;
  if (context && !store) {
    // Profile is not ready yet: under the Chrome runtime, Profile creation after CreateContext
    // is asynchronous, so GetForContext returns null until ready. On slow machines an immediate
    // read after engine restart can hit this window; wait until ready, or fail on timeout
    // (without recursing back into Handle).
    if (waited_ms < kDataLoadWaitMs) {
      CefPostDelayedTask(TID_UI,
                         base::BindOnce(&AutofillService::HandleWhenLoaded, self, browser,
                                        std::move(message), std::move(owner),
                                        waited_ms + kDataLoadPollMs),
                         kDataLoadPollMs);
      return;
    }
    self->channel_->SendError(message.request_id, "Browser profile is not ready yet");
    return;
  }
  BodyReader op_reader(message.body);
  const uint8_t op = op_reader.U8();
  if (store && (op == 0 || op == 4) && !store->IsDataLoaded()) {
    if (waited_ms < kDataLoadWaitMs) {
      CefPostDelayedTask(TID_UI,
                         base::BindOnce(&AutofillService::HandleWhenLoaded, self, browser,
                                        std::move(message), std::move(owner),
                                        waited_ms + kDataLoadPollMs),
                         kDataLoadPollMs);
      return;
    }
    // Still not loaded after timeout (likely no database exists for this profile): read anyway.
    fprintf(stderr, "[vlxhost] Autofill data did not finish loading within %lld ms; reading anyway\n",
            static_cast<long long>(waited_ms));
    SendRecords(self->channel_, message.request_id,
                op == 0 ? store->GetUserDataProfiles() : store->GetCreditCards());
    return;
  }
#endif
  self->Handle(browser, message, owner);
}


CefRefPtr<CefRequestContext> AutofillService::ContextFor(CefRefPtr<CefBrowser> browser) const {
  return browser ? browser->GetHost()->GetRequestContext() : service_context_;
}

void AutofillService::Handle(CefRefPtr<CefBrowser> browser,
                             const Message& message,
                             const ControlChannel::ReplyOwner& owner) {
  BodyReader reader(message.body);
  const uint8_t op = reader.U8();
  const auto mutation_reply = channel_->MakeReply(message.request_id, owner);
  // Password add/remove/clear: use the browser's profile if present, or the profile service
  // channel's bound request context (ContextFor) when there is no browser. Previously, missing
  // browsers cancelled the reply silently, causing profile-service writes to time out on Java.
  if (op >= 9 && op <= 12) {
    if (!mutation_reply.IsActive()) {
      mutation_reply.Cancel();
      return;
    }
    if (browser ? !browser->IsValid() : !service_context_) {
      mutation_reply.Error("Browser or profile context is unavailable");
      return;
    }
  }

  // Op 15 toggles Java-side interception of suggestion popups; it does not touch engine data.
  if (op == 15) {
    const uint8_t enabled = reader.U8();
    if (!reader.ok()) {
      channel_->SendError(message.request_id, "Incomplete parameters");
      return;
    }
    if (suggestions_) {
      suggestions_->SetEnabled(enabled != 0);
    }
    channel_->SendOk(message.request_id);
    return;
  }

  // Enable/disable ops use built-in Chromium preferences rather than the patched store API.
  if (op == 13 || op == 14) {
    CefRefPtr<CefRequestContext> context = ContextFor(browser);
    if (!context) {
      channel_->SendError(message.request_id, "Browser is not created yet");
      return;
    }
    if (op == 13) {
      SendBool(channel_, message.request_id,
               ReadBoolPref(context, kAutofillProfilePref));
      return;
    }
    const uint8_t enabled = reader.U8();
    if (!reader.ok()) {
      channel_->SendError(message.request_id, "Incomplete parameters");
      return;
    }
    std::string error;
    if (!WriteBoolPref(context, kAutofillProfilePref, enabled != 0, &error) ||
        !WriteBoolPref(context, kAutofillCardPref, enabled != 0, &error)) {
      channel_->SendError(message.request_id, error);
      return;
    }
    channel_->SendOk(message.request_id);
    return;
  }

  CefRefPtr<CefRequestContext> context = ContextFor(browser);
  if (!context) {
    channel_->SendError(message.request_id, "Browser profile context is unavailable");
    return;
  }
  CefRefPtr<CefAutofillStore> store =
      CefAutofillStore::GetForContext(context);
  if (!store) {
#if defined(VLX_CEF_AUTOFILL_DATA_LOADED)
    HandleWhenLoaded(this, browser, message, owner, 0);   // Profile is likely still initializing; wait for it.
#else
    channel_->SendError(message.request_id, "This CEF build does not include the autofill interface");
#endif
    return;
  }

  bool query_result_v2 = false;
#if defined(VLX_CEF_AUTOFILL_QUERY_RESULT_VERSION) && \
    VLX_CEF_AUTOFILL_QUERY_RESULT_VERSION >= 2
  if (op == 8 || op == 11) {
    // This is an actual linked-library capability, not a header-only promise.
    query_result_v2 = CefAutofillStore::GetQueryResultVersion() >= 2;
    if (!query_result_v2) {
      channel_->MakeReply(message.request_id, owner)
          .Error("Engine does not support distinguishing password query success vs. error");
      return;
    }
  }
#endif

  bool mutation_result_v1 = false;
#if defined(VLX_CEF_AUTOFILL_MUTATION_RESULT_VERSION) && \
    VLX_CEF_AUTOFILL_MUTATION_RESULT_VERSION >= 1
  if (op >= 9 && op <= 12) {
    mutation_result_v1 = CefAutofillStore::GetMutationResultVersion() >= 1;
    if (!mutation_result_v1) {
      mutation_reply.Error("Engine does not support password mutation completion results");
      return;
    }
  }
#endif

#if defined(VLX_CEF_AUTOFILL_DATA_LOADED)
  // Addresses and credit cards load asynchronously when a profile first opens; an empty list
  // before load completes does not mean there is no data, so wait until loaded.
  if ((op == 0 || op == 4) && !store->IsDataLoaded()) {
    HandleWhenLoaded(this, browser, message, owner, 0);
    return;
  }
#endif

  switch (op) {
    case 0:
      SendRecords(channel_, message.request_id, store->GetUserDataProfiles());
      return;
    case 1: {
      CefRefPtr<CefDictionaryValue> record = ReadRecord(reader);
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
      SendStrings(channel_, message.request_id,
                  {store->AddUserDataProfile(record)});
      return;
    }
    case 2: {
      const std::string guid = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
      SendBool(channel_, message.request_id,
               store->RemoveUserDataProfile(guid));
      return;
    }
    case 3:
      store->ClearUserDataProfiles();
      channel_->SendOk(message.request_id);
      return;
    case 4:
      SendRecords(channel_, message.request_id, store->GetCreditCards());
      return;
    case 5: {
      CefRefPtr<CefDictionaryValue> record = ReadRecord(reader);
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
      SendStrings(channel_, message.request_id, {store->AddCreditCard(record)});
      return;
    }
    case 6: {
      const std::string guid = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
      SendBool(channel_, message.request_id, store->RemoveCreditCard(guid));
      return;
    }
    case 7:
      store->ClearCreditCards();
      channel_->SendOk(message.request_id);
      return;
    case 8:
      store->GetPasswordRecords(
          new PasswordRecordsSink(channel_->MakeReply(message.request_id, owner),
                                  query_result_v2));
      return;
    case 9: {
      CefRefPtr<CefDictionaryValue> record = ReadRecord(reader);
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
      if (!record->GetBool("blocked") && record->GetString("password").empty()) {
        channel_->SendError(message.request_id, "Saved password cannot be empty");
        return;
      }
      if (record->GetBool("blocked")) {
        // Also protect the legacy ABI's upstream blocklist CHECK.
        record->SetString("login", "");
        record->SetString("password", "");
      }
#if defined(VLX_CEF_AUTOFILL_MUTATION_RESULT_VERSION) && \
    VLX_CEF_AUTOFILL_MUTATION_RESULT_VERSION >= 1
      if (mutation_result_v1) {
        if (!mutation_reply.IsActive()) return;
        store->AddPasswordRecordAsync(record, MutationSink(mutation_reply, true));
        return;
      }
#endif
      // Legacy bool remains admission only, not mutation completion.
      SendBool(channel_, message.request_id, store->AddPasswordRecord(record));
      return;
    }
    case 10: {
      const std::string url = reader.Str();
      const std::string login = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
#if defined(VLX_CEF_AUTOFILL_MUTATION_RESULT_VERSION) && \
    VLX_CEF_AUTOFILL_MUTATION_RESULT_VERSION >= 1
      if (mutation_result_v1) {
        if (!mutation_reply.IsActive()) return;
        store->RemovePasswordRecordAsync(url, login, MutationSink(mutation_reply, false));
        return;
      }
#endif
      store->RemovePasswordRecord(url, login);
      channel_->SendOk(message.request_id);
      return;
    }
    case 11: {
      const std::string url = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
      const std::string origin = HttpOrigin(url);
      if (origin.empty()) {
        channel_->SendError(message.request_id,
                            "URL must contain a valid HTTP(S) origin");
        return;
      }
      store->GetPasswordRecords(new PasswordOriginRemovalSink(
          channel_->MakeReply(message.request_id, owner), browser, store, origin,
          query_result_v2, mutation_result_v1));
      return;
    }
    case 12: {
      const double begin = reader.F64();
      const double end = reader.F64();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
#if defined(VLX_CEF_AUTOFILL_MUTATION_RESULT_VERSION) && \
    VLX_CEF_AUTOFILL_MUTATION_RESULT_VERSION >= 1
      if (mutation_result_v1) {
        if (!mutation_reply.IsActive()) return;
        store->ClearPasswordRecordsAsync(begin, end, MutationSink(mutation_reply, false));
        return;
      }
#endif
      store->ClearPasswordRecords(begin, end);
      channel_->SendOk(message.request_id);
      return;
    }
    default:
      channel_->SendError(message.request_id,
                          "Unknown autofill op " + std::to_string(op));
      return;
  }
}

// ---------------------------------------------------------------- Autofill Suggestions

CefRefPtr<CefAutofillSuggestionsCallback>
AutofillSuggestionsService::TakePending() {
  CefRefPtr<CefAutofillSuggestionsCallback> callback = pending_;
  pending_ = nullptr;
  pending_browser_id_ = 0;
  pending_count_ = 0;
  pending_acceptable_.clear();
  return callback;
}

void AutofillSuggestionsService::SetEnabled(bool enabled) {
  enabled_ = enabled;
  if (!enabled) {
    CefRefPtr<CefAutofillSuggestionsCallback> callback = TakePending();
    if (callback) {
      channel_->SendEvent(msg::kAutofillSuggestionsHidden, {});
      callback->Cancel();
    }
  }
}

void AutofillSuggestionsService::ResetForBrowser(int browser_id) {
  if (!pending_ || pending_browser_id_ != browser_id) {
    return;
  }
  CefRefPtr<CefAutofillSuggestionsCallback> callback = TakePending();
  channel_->SendEvent(msg::kAutofillSuggestionsHidden, {});
  callback->Cancel();
}

void AutofillSuggestionsService::Pick(int index, uint32_t request_id) {
  if (!pending_) {
    if (index < 0) {
      channel_->SendOk(request_id);
    } else {
      channel_->SendError(request_id, "Autofill suggestions list is no longer active");
    }
    return;
  }
  if (index >= 0 && static_cast<std::size_t>(index) >= pending_count_) {
    channel_->SendError(request_id, "Autofill suggestion index out of range");
    return;
  }
  if (index >= 0 &&
      (static_cast<std::size_t>(index) >= pending_acceptable_.size() ||
       !pending_acceptable_[static_cast<std::size_t>(index)])) {
    channel_->SendError(request_id, "Autofill suggestion is not acceptable");
    return;
  }
  CefRefPtr<CefAutofillSuggestionsCallback> callback = TakePending();
  // Notify that the old list is hidden first; Accept/Cancel may synchronously trigger another list.
  channel_->SendEvent(msg::kAutofillSuggestionsHidden, {});
  if (index < 0) {
    callback->Cancel();
  } else {
    callback->Accept(index);
  }
  // CEF's callback does not report execution outcome; OK only means the action was invoked.
  channel_->SendOk(request_id);
}

bool AutofillSuggestionsService::OnShowSuggestions(
    CefRefPtr<CefBrowser> browser,
    CefRefPtr<CefListValue> suggestions,
    int x,
    int y,
    int width,
    int height,
    CefRefPtr<CefAutofillSuggestionsCallback> callback) {
  const std::size_t count = suggestions ? suggestions->GetSize() : 0;
  if (!enabled_ || !browser || !callback || !suggestions ||
      count > static_cast<std::size_t>(std::numeric_limits<int32_t>::max())) {
    return false;
  }
  std::vector<bool> acceptable;
  acceptable.reserve(count);
  for (std::size_t i = 0; i < count; ++i) {
    CefRefPtr<CefDictionaryValue> row = suggestions->GetDictionary(i);
    acceptable.push_back(row && row->GetType("acceptable") == VTYPE_BOOL &&
                         row->GetBool("acceptable"));
  }
  // Cancel any previous pending list so the engine is not left waiting for a reply that never comes.
  if (pending_) {
    CefRefPtr<CefAutofillSuggestionsCallback> previous = TakePending();
    channel_->SendEvent(msg::kAutofillSuggestionsHidden, {});
    previous->Cancel();
  }
  pending_ = callback;
  pending_browser_id_ = browser->GetIdentifier();
  pending_count_ = count;
  pending_acceptable_ = std::move(acceptable);

  BodyWriter writer;
  writer.I32(x).I32(y).I32(width).I32(height);
  writer.I32(int32_t(count));
  for (size_t i = 0; i < count; ++i) {
    WriteRecord(writer, suggestions->GetDictionary(i));
  }
  channel_->SendEvent(msg::kAutofillSuggestions, writer.Take());
  return true;
}

void AutofillSuggestionsService::OnHideSuggestions(
    CefRefPtr<CefBrowser> browser) {
  if (!browser || !pending_ ||
      pending_browser_id_ != browser->GetIdentifier()) {
    return;
  }
  // Engine is hiding the list itself; invalidate the handle without replying.
  TakePending();
  channel_->SendEvent(msg::kAutofillSuggestionsHidden, {});
}

// ---------------------------------------------------------------- Chrome Extensions

void ExtensionsService::Handle(CefRefPtr<CefBrowser> browser,
                               const Message& message) {
  BodyReader reader(message.body);
  const uint8_t op = reader.U8();

  CefRefPtr<CefRequestContext> context = (browser ? ContextOf(browser) : service_context_);
  if (!context) {
    channel_->SendError(message.request_id, "Browser profile context is unavailable");
    return;
  }
  CefRefPtr<CefExtensionManager> manager =
      CefExtensionManager::GetForContext(context);
  if (!manager) {
    channel_->SendError(message.request_id, "This CEF build does not include the extensions interface");
    return;
  }

  switch (op) {
    case 0:
      SendRecords(channel_, message.request_id, manager->GetExtensions());
      return;
    case 1: {
      const std::string path = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
      manager->Install(path,
                       new ExtensionInstallSink(channel_, message.request_id));
      return;
    }
    case 2: {
      const std::string id = reader.Str();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
      SendBool(channel_, message.request_id, manager->Uninstall(id));
      return;
    }
    case 3: {
      const std::string id = reader.Str();
      const uint8_t enabled = reader.U8();
      if (!reader.ok()) {
        channel_->SendError(message.request_id, "Incomplete parameters");
        return;
      }
      SendBool(channel_, message.request_id,
               manager->SetEnabled(id, enabled != 0));
      return;
    }
    default:
      channel_->SendError(message.request_id,
                          "Unknown extensions op " + std::to_string(op));
      return;
  }
}

}  // namespace vlx

#else  // Unpatched engine

namespace vlx {
namespace {

const char kUnsupported[] = "The current engine does not support this capability: spell check, autofill, and extensions require a patched CEF build";

}  // namespace

void SpellCheckService::Handle(CefRefPtr<CefBrowser> browser, const Message& message) {
  channel_->SendError(message.request_id, kUnsupported);
}

void AutofillService::Handle(CefRefPtr<CefBrowser> browser,
                             const Message& message,
                             const ControlChannel::ReplyOwner& owner) {
  channel_->MakeReply(message.request_id, owner).Error(kUnsupported);
}

void AutofillSuggestionsService::Pick(int index, uint32_t request_id) {
  if (index < 0) {
    channel_->SendOk(request_id);
  } else {
    channel_->SendError(request_id, kUnsupported);
  }
}

void AutofillSuggestionsService::ResetForBrowser(int browser_id) {}

void ExtensionsService::Handle(CefRefPtr<CefBrowser> browser, const Message& message) {
  channel_->SendError(message.request_id, kUnsupported);
}

}  // namespace vlx

#endif  // defined(VLX_CEF_PATCHED)
