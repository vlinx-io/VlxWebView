# Chromium and CEF Patches

Patches are organized into two scope directories and applied in the order listed in `../cef-lock.json`:

* `chromium/` -- applied to `chromium/src` (upstream Chromium modifications)
* `cef/` -- applied to `chromium/src/cef` (CEF embedding layer extensions)

Every patch is tracked in the `patches` array of [`../cef-lock.json`](../cef-lock.json) with its scope, filename, and SHA-256 digest. After adding or modifying any patch file, run `../02-patch.sh --relock` to refresh the lock digests.

See [`../README.md`](../README.md) for the full source synchronization, patching, and build workflow.

## Patch Inventory

| Patch | Modification | Purpose |
| --- | --- | --- |
| `chromium/0001-autofill-suggestions-hook` | Hooks `ChromeAutofillClient::ShowAutofillSuggestionsImpl` and `HideSuggestions` | Forwards autofill popup sessions to the CEF layer in off-screen rendering mode where no native browser window exists to host Chromium's popup widget |
| `chromium/0002-cef-otr-memory-services` | Configures `PersonalDataManager` and autofill/password factories for explicit CEF off-the-record profiles | Provides isolated in-memory storage databases for explicit incognito CRUD operations without leaking into or reading from parent profile storage |
| `chromium/0003-password-mutation-results` | Adds `RegisterMutation` and explicit result callbacks on `PasswordStore` | Reports per-operation completion and error status for programmatic credential additions, updates, and removals |
| `chromium/0004-folder-upload-windowless` | Marks client-approved directory selections as consented in `FileSelectHelper` for windowless CEF browsers | Prevents directory uploads (`webkitdirectory`) from hanging on a tab-modal confirmation dialog that cannot be displayed without a native window |
| `cef/0001-osr-mac-internal-select-popup` | Sets `prefs->should_disable_external_popups = true` for windowless browsers under `BUILDFLAG(IS_MAC)` in `ChromeContentBrowserClientCef::OverrideWebPreferences` | Switches macOS off-screen `<select>` dropdowns from native `NSMenu` (which requires a real `NSView`) to Blink's internal `WebPagePopup` |
| `cef/0002-vlx-api-build-files` | Registers the four new browser implementation source pairs in `BUILD.gn` (`libcef_static`) | Compiles the spell-check, autofill store, extension manager, and autofill suggestion implementations into `libcef` |
| `cef/0003-spellcheck-api` | Adds `include/cef_spell_checker.h` and `libcef/browser/spell_checker_impl.*` | Exposes spell-check enablement, language lists, custom dictionary management, and macOS OS spell-checker suggestions |
| `cef/0004-autofill-store-api` | Adds `include/cef_autofill_store.h` and `libcef/browser/autofill_store_impl.*` | Exposes CRUD queries and mutations for autofill addresses, credit cards, and saved credentials |
| `cef/0005-extension-manager-api` | Adds `include/cef_extension_manager.h` and `libcef/browser/extension_manager_impl.*` | Exposes loading, unloading, listing, and enabling/disabling Chrome extensions per request context |
| `cef/0006-autofill-suggestions-api` | Adds `include/cef_autofill_suggestions.h` and `libcef/browser/autofill_suggestions_impl.*` | Delivers autofill suggestion popups and selection/dismissal callbacks to the embedder |
| `cef/0007-otr-bootstrap-memory` | Adds `in_memory_profile.h` and safe `AsProfileIfAlive()` access on `CefBrowserContext` | Coordinates explicit CEF off-the-record profile initialization and safe shutdown checks for asynchronous profile services |

## Coupling Notes When Reverting or Rebasing Individual Patches

* `cef/0002-vlx-api-build-files` registers the source files for `cef/0003`, `cef/0004`, `cef/0005`, and `cef/0006` together in `BUILD.gn`. If you omit one of those API patches during a rebase test, also remove its `.cc`/`.h` entries from `cef/0002` so GN does not fail on missing source files.
* Several Chromium and CEF patches form pairs and must be kept or reverted together:
  * `chromium/0001-autofill-suggestions-hook` and `cef/0006-autofill-suggestions-api`
  * `chromium/0002-cef-otr-memory-services` and `cef/0007-otr-bootstrap-memory`
  * `chromium/0003-password-mutation-results` and `cef/0004-autofill-store-api`

## Exporting Patches That Add New Files

[`../make-patch.sh`](../make-patch.sh) runs `git add -N` on the target paths before invoking `git diff`. Plain `git diff` ignores untracked files, so omitting `git add -N` would silently drop newly added headers and implementation files from the exported `.patch`.

## Regenerating CEF C API Bindings After Header Changes

Whenever public headers under `include/` are added or modified, regenerate CEF's C API wrapper glue and experimental API hashes:

```sh
cd <chromium>/src/cef
python3 tools/translator.py --root-dir .          # Generates capi headers, cpptoc/ctocpp wrappers, and cef_paths.gypi
python3 tools/version_manager.py -u --fast-check  # Updates experimental API hashes
```

Generated C API files are listed in CEF's `.gitignore` and are intentionally excluded from `.patch` files. `build.py patch` executes both tools automatically after applying patches.
