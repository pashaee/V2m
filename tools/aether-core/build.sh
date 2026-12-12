#!/usr/bin/env bash
#
# Builds the three Aether core executables into app/libs/<abi>/ (see README.md).
#
#   ./tools/aether-core/build.sh --aether ../Aether --psiphon ../psiphon-tunnel-core --lyrebird ../lyrebird
#
# Anything not passed is skipped with a message, so this can be run incrementally while developing.
set -euo pipefail

APP_LIBS="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)/app/libs"
ABIS="${ABIS:-arm64-v8a armeabi-v7a}"

AETHER_DIR=""
PSIPHON_DIR=""
LYREBIRD_DIR=""

usage() {
    sed -n '2,8p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
    exit "${1:-0}"
}

while [ $# -gt 0 ]; do
    case "$1" in
        --aether) AETHER_DIR="${2:-}"; shift 2 ;;
        --psiphon) PSIPHON_DIR="${2:-}"; shift 2 ;;
        --lyrebird) LYREBIRD_DIR="${2:-}"; shift 2 ;;
        -h|--help) usage 0 ;;
        *) echo "unknown option: $1" >&2; usage 1 ;;
    esac
done

# rust triple, and the clang wrapper the dynamic linker name comes from (minSdk 29).
triple_of() {
    case "$1" in
        arm64-v8a) echo "aarch64-linux-android aarch64-linux-android29-clang" ;;
        armeabi-v7a) echo "armv7-linux-androideabi armv7a-linux-androideabi29-clang" ;;
        x86_64) echo "x86_64-linux-android x86_64-linux-android29-clang" ;;
        *) echo "" ;;
    esac
}

if [ -n "$AETHER_DIR" ]; then
    : "${ANDROID_NDK_HOME:?ANDROID_NDK_HOME must point at an installed NDK (r27+)}"
    TOOLCHAIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt"
    TOOLCHAIN="$(echo "$TOOLCHAIN"/*)"
    [ -d "$TOOLCHAIN/bin" ] || { echo "no NDK toolchain under $TOOLCHAIN" >&2; exit 1; }
    command -v cargo >/dev/null || { echo "cargo not found" >&2; exit 1; }
fi

for abi in $ABIS; do
    read -r triple cc < <(triple_of "$abi")
    if [ -z "$triple" ]; then
        echo "== $abi: not a supported ABI, skipped"
        continue
    fi
    target_dir="$APP_LIBS/$abi"
    mkdir -p "$target_dir"
    echo "== $abi"

    if [ -n "$AETHER_DIR" ]; then
        echo "   libaether.so"
        rustup target add "$triple" >/dev/null 2>&1 || true
        env_name="CARGO_TARGET_$(echo "$triple" | tr '[:lower:]-' '[:upper:]_')_LINKER"
        ( cd "$AETHER_DIR" \
            && env "$env_name=$TOOLCHAIN/bin/$cc" \
                   cargo build --release --features tor --target "$triple" ) \
            || { echo "   cargo build failed for $abi" >&2; exit 1; }
        cp "$AETHER_DIR/target/$triple/release/aether" "$target_dir/libaether.so" \
            || { echo "   aether binary missing" >&2; exit 1; }
    fi

    if [ -n "$PSIPHON_DIR" ]; then
        echo "   libpsiphon-tunnel-core.so (skip if its own build script is used)"
        if [ -x "$PSIPHON_DIR/build.sh" ]; then "$PSIPHON_DIR/build.sh" "$abi" "$target_dir/libpsiphon-tunnel-core.so"; fi
    fi

    if [ -n "$LYREBIRD_DIR" ]; then
        echo "   liblyrebird.so"
        # A plain GOOS=android build needs cgo, so the transport is built as a static Linux ELF for
        # the target architecture and exec'd from the app's own data dir; see PattNG's compile-pt.sh.
        case "$abi" in
            arm64-v8a) goarch=arm64 ;;
            armeabi-v7a) goarch=arm ; export GOARM=7 ;;
            x86_64) goarch=amd64 ;;
        esac
        ( cd "$LYREBIRD_DIR" \
            && CGO_ENABLED=0 GOOS=linux GOARCH="$goarch" \
                   go build -trimpath -ldflags "-s -w" -o "$target_dir/liblyrebird.so" ./cmd/lyrebird ) \
            || { echo "   lyrebird build failed for $abi" >&2; exit 1; }
    fi
done

echo
echo "Done. Packed files:"
find "$APP_LIBS" -name 'libaether.so' -o -name 'libpsiphon-tunnel-core.so' -o -name 'liblyrebird.so' | sort
