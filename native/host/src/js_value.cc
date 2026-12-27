#include "js_value.h"

#include "include/cef_parser.h"

#include <cstdlib>

namespace vlx {

JsValue JsValue::Undefined() {
  return JsValue{};
}

JsValue JsValue::Null() {
  JsValue value;
  value.kind = JsKind::kNull;
  return value;
}

JsValue JsValue::Bool(bool b) {
  JsValue value;
  value.kind = JsKind::kBool;
  value.bool_value = b;
  return value;
}

JsValue JsValue::Int(int32_t i) {
  JsValue value;
  value.kind = JsKind::kInt;
  value.int_value = i;
  return value;
}

JsValue JsValue::Double(double d) {
  JsValue value;
  value.kind = JsKind::kDouble;
  value.double_value = d;
  return value;
}

JsValue JsValue::Str(std::string s) {
  JsValue value;
  value.kind = JsKind::kString;
  value.string_value = std::move(s);
  return value;
}

JsValue JsValue::Object(int64_t handle, std::string type_name, std::string json) {
  JsValue value;
  value.kind = JsKind::kObject;
  value.handle = handle;
  value.type_name = std::move(type_name);
  value.json = std::move(json);
  return value;
}

JsValue JsValue::Bytes(std::string data) {
  JsValue value;
  value.kind = JsKind::kBytes;
  value.string_value = std::move(data);
  return value;
}

JsValue JsValue::JavaObject(int64_t id) {
  JsValue value;
  value.kind = JsKind::kJavaObject;
  value.handle = id;
  return value;
}

JsValue JsValue::Exception(std::string message) {
  JsValue value;
  value.kind = JsKind::kException;
  value.string_value = std::move(message);
  return value;
}

JsValue JsValue::Node(DomNodeRef node) {
  JsValue value;
  value.kind = JsKind::kDomNode;
  value.node = std::move(node);
  return value;
}

CefRefPtr<CefListValue> EncodeJsValue(const JsValue& value) {
  CefRefPtr<CefListValue> list = CefListValue::Create();
  list->SetInt(0, int(value.kind));
  switch (value.kind) {
    case JsKind::kUndefined:
    case JsKind::kNull:
      break;
    case JsKind::kBool:
      list->SetBool(1, value.bool_value);
      break;
    case JsKind::kInt:
      list->SetInt(1, value.int_value);
      break;
    case JsKind::kDouble:
      list->SetDouble(1, value.double_value);
      break;
    case JsKind::kString:
    case JsKind::kException:
      list->SetString(1, value.string_value);
      break;
    case JsKind::kObject:
      // Handle IDs are 64-bit; CefValue only supports 32-bit int and double, so encode as decimal strings.
      list->SetString(1, std::to_string(value.handle));
      list->SetString(2, value.type_name);
      list->SetString(3, value.json);
      break;
    case JsKind::kBytes:
      list->SetBinary(1, CefBinaryValue::Create(value.string_value.data(),
                                                value.string_value.size()));
      break;
    case JsKind::kJavaObject:
    case JsKind::kJavaFunction:
      list->SetString(1, std::to_string(value.handle));
      break;
    case JsKind::kDomNode:
      list->SetList(1, EncodeDomValue(DomValue::Node(value.node)));
      break;
  }
  return list;
}

bool DecodeJsValue(CefRefPtr<CefListValue> list, JsValue* value) {
  if (!list || list->GetSize() < 1) {
    return false;
  }
  int kind = list->GetInt(0);
  if (kind < int(JsKind::kUndefined) || kind > int(JsKind::kJavaFunction)) {
    return false;
  }
  *value = JsValue{};
  value->kind = JsKind(kind);
  switch (value->kind) {
    case JsKind::kUndefined:
    case JsKind::kNull:
      return true;
    case JsKind::kBool:
      value->bool_value = list->GetBool(1);
      return true;
    case JsKind::kInt:
      value->int_value = list->GetInt(1);
      return true;
    case JsKind::kDouble:
      value->double_value = list->GetDouble(1);
      return true;
    case JsKind::kString:
    case JsKind::kException:
      value->string_value = list->GetString(1).ToString();
      return true;
    case JsKind::kObject:
      if (list->GetSize() < 4) {
        return false;
      }
      value->handle = std::strtoll(list->GetString(1).ToString().c_str(), nullptr, 10);
      value->type_name = list->GetString(2).ToString();
      value->json = list->GetString(3).ToString();
      return true;
    case JsKind::kBytes: {
      CefRefPtr<CefBinaryValue> binary = list->GetBinary(1);
      value->string_value.clear();
      if (binary) {
        value->string_value.resize(binary->GetSize());
        if (!value->string_value.empty()) {
          binary->GetData(value->string_value.data(), value->string_value.size(), 0);
        }
      }
      return true;
    }
    case JsKind::kJavaObject:
    case JsKind::kJavaFunction:
      value->handle = std::strtoll(list->GetString(1).ToString().c_str(), nullptr, 10);
      return true;
    case JsKind::kDomNode: {
      DomValue node;
      if (list->GetSize() != 2 || list->GetType(1) != VTYPE_LIST ||
          !DecodeDomValue(list->GetList(1), &node) || node.kind != DomKind::kNode ||
          node.node.handle == 0 || node.node.context_id == 0 ||
          node.node.node_type < 1 || node.node.node_type > 12) return false;
      value->node = std::move(node.node);
      return true;
    }
  }
  return false;
}

void WriteJsValue(BodyWriter& writer, const JsValue& value) {
  writer.U8(uint8_t(value.kind));
  switch (value.kind) {
    case JsKind::kUndefined:
    case JsKind::kNull:
      break;
    case JsKind::kBool:
      writer.U8(value.bool_value ? 1 : 0);
      break;
    case JsKind::kInt:
      writer.I32(value.int_value);
      break;
    case JsKind::kDouble:
      writer.F64(value.double_value);
      break;
    case JsKind::kString:
    case JsKind::kException:
      writer.Str(value.string_value);
      break;
    case JsKind::kObject:
      writer.I64(value.handle).Str(value.type_name).Str(value.json);
      break;
    case JsKind::kBytes:
      writer.Bytes(std::vector<uint8_t>(value.string_value.begin(), value.string_value.end()));
      break;
    case JsKind::kJavaObject:
    case JsKind::kJavaFunction:
      writer.I64(value.handle);
      break;
    case JsKind::kDomNode:
      writer.I64(value.node.handle).I32(value.node.node_type)
          .Str(value.node.node_name).I64(value.node.context_id);
      break;
  }
}

bool ReadJsValue(BodyReader& reader, JsValue* value) {
  uint8_t kind = reader.U8();
  if (!reader.ok() || kind > uint8_t(JsKind::kJavaFunction)) {
    return false;
  }
  *value = JsValue{};
  value->kind = JsKind(kind);
  switch (value->kind) {
    case JsKind::kUndefined:
    case JsKind::kNull:
      break;
    case JsKind::kBool:
      value->bool_value = reader.U8() != 0;
      break;
    case JsKind::kInt:
      value->int_value = reader.I32();
      break;
    case JsKind::kDouble:
      value->double_value = reader.F64();
      break;
    case JsKind::kString:
    case JsKind::kException:
      value->string_value = reader.Str();
      break;
    case JsKind::kObject:
      value->handle = reader.I64();
      value->type_name = reader.Str();
      value->json = reader.Str();
      break;
    case JsKind::kBytes: {
      std::vector<uint8_t> bytes = reader.Bytes();
      value->string_value.assign(bytes.begin(), bytes.end());
      break;
    }
    case JsKind::kJavaObject:
    case JsKind::kJavaFunction:
      value->handle = reader.I64();
      break;
    case JsKind::kDomNode:
      value->node.handle = reader.I64();
      value->node.node_type = reader.I32();
      value->node.node_name = reader.Str();
      value->node.context_id = reader.I64();
      if (value->node.handle == 0 || value->node.context_id == 0 ||
          value->node.node_type < 1 || value->node.node_type > 12) return false;
      break;
  }
  return reader.ok();
}


namespace {

// Binary values cannot be serialized directly to JSON; wrap them as {"b64": "..."} recursively.
CefRefPtr<CefValue> ToWireValue(CefRefPtr<CefValue> value) {
  CefRefPtr<CefValue> out = CefValue::Create();
  switch (value->GetType()) {
    case VTYPE_BINARY: {
      CefRefPtr<CefBinaryValue> binary = value->GetBinary();
      std::string bytes(binary ? binary->GetSize() : 0, '\0');
      if (!bytes.empty()) binary->GetData(bytes.data(), bytes.size(), 0);
      CefRefPtr<CefDictionaryValue> dict = CefDictionaryValue::Create();
      dict->SetString("b64", CefBase64Encode(bytes.data(), bytes.size()));
      out->SetDictionary(dict);
      return out;
    }
    case VTYPE_LIST: {
      CefRefPtr<CefListValue> in = value->GetList();
      CefRefPtr<CefListValue> list = CefListValue::Create();
      for (size_t i = 0; i < in->GetSize(); ++i) list->SetValue(i, ToWireValue(in->GetValue(i)));
      out->SetList(list);
      return out;
    }
    default:
      return value->Copy();
  }
}

CefRefPtr<CefValue> FromWireValue(CefRefPtr<CefValue> value) {
  CefRefPtr<CefValue> out = CefValue::Create();
  switch (value->GetType()) {
    case VTYPE_DICTIONARY: {
      CefRefPtr<CefBinaryValue> decoded = CefBase64Decode(value->GetDictionary()->GetString("b64"));
      if (decoded) {
        out->SetBinary(decoded);
      } else {
        out->SetBinary(CefBinaryValue::Create("", 0));
      }
      return out;
    }
    case VTYPE_LIST: {
      CefRefPtr<CefListValue> in = value->GetList();
      CefRefPtr<CefListValue> list = CefListValue::Create();
      for (size_t i = 0; i < in->GetSize(); ++i) list->SetValue(i, FromWireValue(in->GetValue(i)));
      out->SetList(list);
      return out;
    }
    default:
      return value->Copy();
  }
}

}  // namespace

std::string ListToWire(CefRefPtr<CefListValue> list) {
  CefRefPtr<CefValue> value = CefValue::Create();
  value->SetList(list);
  return CefWriteJSON(ToWireValue(value), JSON_WRITER_DEFAULT).ToString();
}

CefRefPtr<CefListValue> WireToList(const std::string& wire) {
  CefRefPtr<CefValue> parsed = CefParseJSON(wire, JSON_PARSER_RFC);
  if (!parsed || parsed->GetType() != VTYPE_LIST) return nullptr;
  return FromWireValue(parsed)->GetList();
}

}  // namespace vlx
