# CEF Build, Distribution Verification, and Engine Switching

This directory contains the tooling, version lock, and custom Chromium/CEF patches used to fetch, verify, build, and install CEF distributions for `vlxhost`.

The current locked baseline in [`cef-lock.json`](cef-lock.json) is CEF `151.3.24+g2384915+chromium-151.0.7922.174` with eleven patches (four in `patches/chromium/` and seven in `patches/cef/`). Both the prebuilt distribution fetcher (`../fetch_cef.py`) and the native host CMake build (`../CMakeLists.txt`) read [`cef-lock.json`](cef-lock.json) as the single source of truth for versions, commits, patch SHA-256 digests, official archive SHA-1/size metadata, GN target CPUs, and host architectures across all seven supported targets.

## Target Matrix

| Target Name | GN CPU | Host `PROJECT_ARCH` | Build Environment | Sandbox Mechanism |
| --- | --- | --- | --- | --- |
| `windows32` | `x86` | `x86` | Windows, x86 Visual Studio environment | Matching `bootstrap.exe`, `chrome_elf.dll`, and host DLL |
| `windows64` | `x64` | `x86_64` | Windows, x64 Visual Studio environment | Matching `bootstrap.exe`, `chrome_elf.dll`, and host DLL |
| `windowsarm64` | `arm64` | `arm64` | Windows, ARM64 Visual Studio toolchain | Matching ARM64 `bootstrap.exe`, `chrome_elf.dll`, and host DLL |
| `macosx64` | `x64` | `x86_64` | macOS, Xcode | `libcef_sandbox.dylib` in framework + helper bundles |
| `macosarm64` | `arm64` | `arm64` | macOS, Xcode | `libcef_sandbox.dylib` in framework + helper bundles |
| `linux64` | `x64` | `x86_64` | Linux, matching dependencies / sysroot | Unprivileged user, PID, and network namespaces + `seccomp` |
| `linuxarm64` | `arm64` | `arm64` | Linux, ARM64 sysroot / cross toolchain | Unprivileged user, PID, and network namespaces + `seccomp` (no SUID helper) |

Cross-CPU builds on the same OS (such as macOS x64/arm64, Windows ARM64, or Linux ARM64 with a sysroot) require the corresponding native or cross compiler toolchain; cross-OS builds are rejected by the build scripts. Cross-compilation verifies compilation and linking only -- runtime, sandbox, and persistence verification must still run on a real target machine.

## Fetching Official Prebuilt Distributions

Official prebuilt CEF archives allow building `vlxhost` quickly without compiling Chromium from source (extended patched capabilities such as autofill storage, spell-checker management, Chrome extensions, and macOS off-screen `<select>` popups will report unsupported on official builds):

```sh
python3 native/host/fetch_cef.py windows64 --describe
python3 native/host/fetch_cef.py windows64
python3 native/host/fetch_cef.py windows64 --verify-only
# The shell wrapper accepts the target name and forwards all Python flags:
native/host/fetch_cef.sh macosarm64 --describe
```

* `--describe` prints the locked target metadata without downloading anything. When the target argument is omitted, the host OS and CPU are detected automatically (unknown CPUs or unsupported 32-bit combinations fail explicitly rather than defaulting to `x64`; pass `windows32` explicitly when targeting 32-bit Windows on a 64-bit host).
* Archives are cached under `~/Temp/vlx-webview-cef/` (override via `--cache`) and verified against the locked upstream SHA-1 digest and byte size before extraction.
* Extraction runs in an isolated staging directory and rejects path traversal, out-of-tree symlinks, hard links, and special device files. Afterward, `distribution.py` validates `cef_version.h`, PE/ELF/Mach-O binary headers, required resources, and sandbox binaries, then writes `VLX_DISTRIBUTION.json` recording the distribution source, archive digests, and per-file SHA-256 hashes.
* `--replace` atomically switches an existing `third_party/cef_binary_*` directory to the newly verified distribution, preserving the previous directory as `.backup-<uuid>` and rolling back on failure. Other target platforms in `third_party/` are untouched.
* `--dest` overrides the installation directory (recommended when evaluating candidate versions in an isolated directory).

## Building Patched CEF from Source

Use `build.py` directly on Windows, macOS, and Linux (on macOS and Linux, the `00-check-env.sh` through `04-install.sh` scripts wrap the same `build.py` commands):

```sh
python3 native/host/cef-build/build.py describe --target macosarm64
python3 native/host/cef-build/build.py check --target macosarm64 --offline
python3 native/host/cef-build/build.py sync --target macosarm64
python3 native/host/cef-build/build.py patch --target macosarm64
python3 native/host/cef-build/build.py build --target macosarm64 --jobs 2
python3 native/host/cef-build/build.py install --target macosarm64 --replace
```

Key behaviors and flags:

* **Build root and target:** By default, Chromium and CEF sources are checked out under `~/Temp/vlxbrowser-cef-build/chromium_git/chromium/src` (override via `--build-root` or `VLX_CEF_BUILD_DIR`). Specify the target via `--target` or `VLX_CEF_TARGET`.
* **GN configuration and targets:** Generates only `Release_GN_<cpu>` (`GN_OUT_CONFIGS`) with `is_official_build=true symbol_level=1` (append local flags such as `mac_sdk_path` via `VLX_CEF_EXTRA_GN_DEFINES` when needed). Windows builds `cefclient`, `bootstrap`, and `bootstrapc`; macOS builds `cefclient`; Linux builds `cefsimple` (avoiding GTK header requirements under Chromium's sysroot) plus `chrome_sandbox` so `make_distrib.py` succeeds (note that `vlxhost` never installs or uses the SUID sandbox binary).
* **Deterministic sync and baseline:** `sync` pins `depot_tools`, `automate-git.py` (with SHA-256 verification), `cef`, and `chromium` to the exact commits in `cef-lock.json`, disables `depot_tools` auto-update (`DEPOT_TOOLS_UPDATE=0`), refuses to overwrite dirty checkouts, and records a local baseline commit after CEF's upstream patches apply. If `automate-git.py` completed fetching and CEF patching but failed during project generation, run `build.py finish-sync` to complete bootstrapping, project generation, and baseline recording without re-cloning.
* **Patching and C API generation:** `patch` verifies all patch digests against [`patches/`](patches/README.md), skips already-applied patches idempotently, applies pending patches, and runs `tools/translator.py` and `tools/version_manager.py` to regenerate C API wrappers and experimental API hashes. After editing or adding patches, run `./02-patch.sh --relock` to update `cef-lock.json`.
* **Incremental builds and inspection:** `build` preserves existing GN/Ninja outputs for incremental compilation (`--regen` forces project regeneration; `--gen-only` generates and validates `args.gn` without compiling; `verify-config` checks an existing `args.gn` read-only). `install --replace` verifies the integrity manifest before staging and activating the new distribution in `native/host/third_party/`.

### Verifying Patched Password Store Capabilities

After building a patched distribution, you can run `probe_password_capabilities.py` on a matching host OS and Python architecture before linking or initializing a browser profile:

```sh
python3 native/host/cef-build/probe_password_capabilities.py \
  --root /path/to/cef_binary --target macosarm64 \
  --binary-sha256 <expected-libcef-sha256> \
  --api-hash <expected-platform-CEF_API_HASH_999999>
```

The probe loads the exact library in an isolated subprocess, negotiates experimental API version `999999` via `cef_api_hash(999999, 0)`, verifies the generated platform API hash and `cef_api_version()`, and checks the exported query and mutation capability versions (`query=2`, `mutation=1`) without calling `CefInitialize` or opening any user profile. Follow up with full Java acceptance tests (`EngineAcceptance` and profile persistence suites; see [../../../docs/testing.md](../../../docs/testing.md)).

### Resource Guards, Parallelism, and Process Cleanup

* **Parallelism:** `--jobs` defaults to `2` (and is capped at `2` by default so workstation builds remain responsive). Dedicated build machines can raise the ceiling via `VLX_CEF_MAX_JOBS` (for example `VLX_CEF_MAX_JOBS=12`) while passing `--jobs` explicitly. Subprocesses run at low priority (`nice -n 19` on Unix, `BELOW_NORMAL_PRIORITY_CLASS` on Windows), and file locks prevent concurrent heavy Chromium builds on the same machine or build root.
* **Disk, RAM, and load checks:** Fresh full source builds require at least `16 GiB` physical RAM and `150 GiB` free disk space (`VLX_CEF_FRESH_DISK_GB` can lower the initial threshold on space-constrained builders; a single-target macOS arm64 Release tree uses roughly `52 GiB`). Incremental builds and active compilation enforce a `40 GiB` free-space floor (`VLX_CEF_DISK_FLOOR_GB`), checked every 30 seconds during sync and Ninja execution. Compilation also refuses to start if the 1-minute load average exceeds `1.5x` CPU core count. Distribution installation reserves `1 GiB` of free space on the destination volume.
* **Upstream toolchain requirements (CEF 151):**
  * macOS: macOS 15.6+ build host, Xcode / macOS SDK 26.0+
  * Windows: Visual Studio 2022 17.13.4+ and Windows 11 SDK 10.0.26100.7705+
  * Linux: Ubuntu 20.04+ / Debian 10+ (or equivalent) with `clang` and upstream Chromium build dependencies ([CEF Branches and Building](https://chromiumembedded.github.io/cef/branches_and_building.html))
* **Bounded timeouts and process-tree cleanup:** `--timeout` bounds individual subcommands (default `86400` seconds). On timeout, interruption, or disk-floor abort, Unix `ProcessScope` tracks verified PPID descendants from the spawned root PID (recording PID, start time, and executable identity so reparented Ninja children are still cleaned up safely without matching unrelated processes by name), while Windows terminates the spawned process tree via `taskkill /PID <pid> /T /F`.

## Linking `vlxhost` and Switching Distributions

Configure and build `vlxhost` against the installed distribution:

```sh
cmake -S native/host -B native/host/build -G Ninja \
  -DPROJECT_ARCH=arm64 -DUSE_SANDBOX=ON \
  -DVLX_REQUIRE_PATCHED_CEF=ON -DCMAKE_BUILD_TYPE=Release
nice -n 19 ninja -C native/host/build -j2 vlxhost
```

* When the four patched extension headers (`cef_spell_checker.h`, `cef_autofill_store.h`, `cef_extension_manager.h`, `cef_autofill_suggestions.h`) are present, CMake automatically enables `VLX_CEF_PATCHED=1` and sets `CEF_API_VERSION=999999` across `libcef_dll_wrapper` and `vlxhost` so experimental APIs are retained (including under the Windows sandbox bootstrap).
* Passing `-DVLX_REQUIRE_PATCHED_CEF=ON` fails CMake configuration immediately if an unpatched official CEF package is present instead of a patched distribution.
* After installing a new CEF distribution with `build.py install --replace` or `fetch_cef.py --replace`, re-run the same CMake command and `ninja` incrementally -- CMake hashes the distribution identity into `vlx-cef-identity.txt`, automatically relinking `vlxhost` (and macOS helper bundles) and refreshing copied framework/resource files without deleting `native/host/build`.

## Profile Compatibility, Upgrading Branches, and Tooling Self-Tests

* **Profile directories:** Persistent profiles must configure both `root_cache_path` (instance-level root) and `cache_path` (profile directory); leaving `cache_path` empty creates an in-memory off-the-record request context.
* **Evaluating candidate CEF upgrades:** When testing a newer upstream CEF branch, use an isolated candidate lock file, separate `--build-root` / `--dest` directories, and synthetic test profiles rather than mutating `cef-lock.json` or existing user profile databases in place (Chromium SQLite schemas cannot be downgraded once opened by a newer version). For official-package-only linkage checks, set `"package_only": true` in the candidate lock JSON and pass `--lock` and `-DVLX_CEF_LOCK_FILE` / `-DCEF_ROOT` explicitly.
* **Tooling unit tests:** Validate lock parsing, PE/ELF/Mach-O architecture inspection, safe archive extraction, atomic activation/rollback, resource guards, and subprocess timeout cleanup with:

```sh
PYTHONDONTWRITEBYTECODE=1 python3 native/host/cef-build/test_tooling.py -v
```

For end-to-end host and Java acceptance testing, see [../../../docs/testing.md](../../../docs/testing.md).
