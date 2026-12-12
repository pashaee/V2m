# Aether core binaries

The app runs the [Aether](https://github.com/patterniha/Aether) core as a **separate native
process**. Three executables have to be present in the APK, once per ABI, or an Aether profile
cannot start.

| Binary | Built from | Why |
| --- | --- | --- |
| `libaether.so` | `patterniha/Aether`, Rust, `--features tor` | the tunnel itself |
| `libpsiphon-tunnel-core.so` | `psiphon-tunnel-core`, Go | the carrier Psiphon mode needs |
| `liblyrebird.so` | `lyrebird`, Go, static Linux ELF | the pluggable transport the core runs for Tor |

They are packaged as **JNI libraries**, not as assets, because `nativeLibraryDir` is the only
app-visible directory Android marks executable. That is the reason
`packaging.jniLibs.useLegacyPackaging` must stay `true` in `app/build.gradle.kts`; turning it off
unpacks the files somewhere they cannot be launched from.

## Where they go

```
app/libs/
├── arm64-v8a/
│   ├── libaether.so
│   ├── libpsiphon-tunnel-core.so
│   └── liblyrebird.so
└── armeabi-v7a/
    ├── libaether.so
    ├── libpsiphon-tunnel-core.so
    └── liblyrebird.so
```

`app/libs` is already wired as the JNI source directory (`jniLibs.srcDirs("libs")`), so nothing in
the Gradle files has to change: dropping the three files into each ABI folder is enough for them to
be packed, and a build without them still compiles, installs and lists Aether profiles — it just
refuses to *run* one, with a clear log line.

## Building them

`build.sh` in this directory does the three builds for the two ABIs the app ships. It needs:

- `ANDROID_NDK_HOME` (r27 or newer), with the `aarch64-linux-android29-clang` /
  `armv7a-linux-androideabi29-clang` wrappers in `toolchains/llvm/prebuilt/<host>/bin`
- `cargo` with the Rust targets `aarch64-linux-android` and `armv7-linux-androideabi`
- `go` (1.22 or newer) for the two Go binaries
- a checkout of the three sources (see `--help`)

```bash
./tools/aether-core/build.sh --aether ../Aether --psiphon ../psiphon-tunnel-core --lyrebird ../lyrebird
```

## Notes

- The core is **AGPL-3.0**. Shipping its binary obliges the whole distributed work to AGPL terms;
  keep `open_source_licenses.html` in step with that.
- The core looks for its transports in a `pt/` folder beside the executable, which is read-only in
  the APK. `AetherCoreManager` therefore passes the path through the `AETHER_TOR_PT` environment
  variable, which is what `compile-pt.sh` in the PattNG fork documents.
- Versions are pinned by whatever checkout is built. Record the commit you used here, so a later
  rebuild is reproducible.
