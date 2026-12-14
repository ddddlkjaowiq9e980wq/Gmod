#!/bin/bash
# nillerusr/source-engine 을 Android arm64(aarch64)로 빌드해서 이 프로젝트의 libs/arm64-v8a 에 넣는다.
#
# 실행 환경: x86_64 Linux (Ubuntu 20.04 권장, WSL2 가능). Termux/ARM 폰에서는 안 됨.
#   (엔진의 waf 가 NDK r10e 의 gcc-4.9 + gnustl 구조를 요구하고, 그 NDK 는 x86_64 호스트용이라서)
# 필요 패키지: sudo apt install -y git wget unzip python3 make
#
# 사용법:  scripts/build-engine-arm64.sh   (이 프로젝트 루트에서)
set -e

PROJECT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="${WORK:-$HOME/srceng-arm64-build}"
mkdir -p "$WORK"
cd "$WORK"

if [ ! -d source-engine ]; then
	git clone --recurse-submodules https://github.com/nillerusr/source-engine.git
fi
cd source-engine
git submodule update --init --recursive

if [ ! -d android-ndk-r10e ]; then
	wget -q https://dl.google.com/android/repository/android-ndk-r10e-linux-x86_64.zip
	unzip -q android-ndk-r10e-linux-x86_64.zip
fi
export ANDROID_NDK_HOME="$PWD/android-ndk-r10e/"
export NDK_HOME="$ANDROID_NDK_HOME"

rm -rf build install
# 64비트는 API 21 이상. --togles: 안드로이드용 GLES 렌더러
./waf configure -T release --android=aarch64,4.9,21 --togles --disable-warns
./waf build -j"$(nproc)"
./waf install --destdir="$PWD/install"

OUT="$PROJECT/libs/arm64-v8a"
mkdir -p "$OUT"
find install -name '*.so' -exec cp -v {} "$OUT/" \;

# 엔진이 쓰는 SDL2 (사전 빌드본)
if [ -f lib/android/aarch64/libSDL2.so ]; then
	cp -v lib/android/aarch64/libSDL2.so "$OUT/"
fi

echo
echo "완료. $OUT 의 파일:"
ls -la "$OUT"
echo
echo "APK 빌드:  gradle assembleRelease -Pabis=arm64-v8a --no-daemon"
