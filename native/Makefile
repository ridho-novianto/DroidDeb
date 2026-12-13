# Copyright (c) 2026 Muhammad Slamet Ridho Novianto. All Rights Reserved.
# Proprietary & Source-Available License — see LICENSE and COPYRIGHT_NOTICE.md.
#
# Builds static Linux container launcher binaries for ALL Android ABIs:
#   - arm64-v8a   (aarch64)
#   - armeabi-v7a (armhf / armv7)
#   - x86_64      (amd64)
#   - x86         (i686)
# and installs them into app/src/main/jniLibs/<abi>/libdroiddeb_launcher.so so
# Android extracts the matching executable into applicationInfo.nativeLibraryDir.

CC ?= aarch64-linux-musl-gcc
STRIP ?= aarch64-linux-musl-strip
CFLAGS := -O2 -Wall -Wextra -Werror -std=gnu11 -static
LDFLAGS := -static

BUILD_DIR := build
TARGET := $(BUILD_DIR)/droiddeb-launcher
JNILIBS_BASE := ../app/src/main/jniLibs
APK_BINARY := $(JNILIBS_BASE)/arm64-v8a/libdroiddeb_launcher.so

.PHONY: all musl gnu ndk install-apk all-abis clean sha256

all: $(TARGET)

$(BUILD_DIR):
	mkdir -p $(BUILD_DIR)

$(TARGET): launcher.c | $(BUILD_DIR)
	$(CC) $(CFLAGS) launcher.c -o $(TARGET) $(LDFLAGS)
	-$(STRIP) --strip-unneeded $(TARGET)

musl:
	$(MAKE) CC=aarch64-linux-musl-gcc STRIP=aarch64-linux-musl-strip all

gnu:
	$(MAKE) CC=aarch64-linux-gnu-gcc STRIP=aarch64-linux-gnu-strip all

# Example: make ndk NDK_TOOLCHAIN=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin
ndk:
	@if [ -z "$(NDK_TOOLCHAIN)" ]; then \
		echo "Error: set NDK_TOOLCHAIN to Android NDK LLVM bin directory"; \
		exit 1; \
	fi
	$(MAKE) CC="$(NDK_TOOLCHAIN)/aarch64-linux-android26-clang" \
		STRIP="$(NDK_TOOLCHAIN)/llvm-strip" \
		CFLAGS="-O2 -Wall -Wextra -std=gnu11 -static" \
		LDFLAGS="-static" all

install-apk: $(TARGET)
	mkdir -p $(JNILIBS_BASE)/arm64-v8a
	cp $(TARGET) $(APK_BINARY)
	chmod 0755 $(APK_BINARY)
	@echo "Installed static aarch64 launcher to $(APK_BINARY)"

# Universal Multi-ABI build for GitHub Actions / Ubuntu Linux cross-toolchains
all-abis: | $(BUILD_DIR)
	mkdir -p \
		$(JNILIBS_BASE)/arm64-v8a \
		$(JNILIBS_BASE)/armeabi-v7a \
		$(JNILIBS_BASE)/x86_64 \
		$(JNILIBS_BASE)/x86
	# 1. arm64-v8a (aarch64)
	aarch64-linux-gnu-gcc $(CFLAGS) launcher.c -o $(BUILD_DIR)/droiddeb-launcher-arm64-v8a $(LDFLAGS)
	-aarch64-linux-gnu-strip --strip-unneeded $(BUILD_DIR)/droiddeb-launcher-arm64-v8a
	cp $(BUILD_DIR)/droiddeb-launcher-arm64-v8a $(JNILIBS_BASE)/arm64-v8a/libdroiddeb_launcher.so
	chmod 0755 $(JNILIBS_BASE)/arm64-v8a/libdroiddeb_launcher.so
	# 2. armeabi-v7a (armhf)
	arm-linux-gnueabihf-gcc $(CFLAGS) launcher.c -o $(BUILD_DIR)/droiddeb-launcher-armeabi-v7a $(LDFLAGS)
	-arm-linux-gnueabihf-strip --strip-unneeded $(BUILD_DIR)/droiddeb-launcher-armeabi-v7a
	cp $(BUILD_DIR)/droiddeb-launcher-armeabi-v7a $(JNILIBS_BASE)/armeabi-v7a/libdroiddeb_launcher.so
	chmod 0755 $(JNILIBS_BASE)/armeabi-v7a/libdroiddeb_launcher.so
	# 3. x86_64 (amd64)
	gcc $(CFLAGS) launcher.c -o $(BUILD_DIR)/droiddeb-launcher-x86_64 $(LDFLAGS)
	-strip --strip-unneeded $(BUILD_DIR)/droiddeb-launcher-x86_64
	cp $(BUILD_DIR)/droiddeb-launcher-x86_64 $(JNILIBS_BASE)/x86_64/libdroiddeb_launcher.so
	chmod 0755 $(JNILIBS_BASE)/x86_64/libdroiddeb_launcher.so
	# 4. x86 (i686)
	i686-linux-gnu-gcc $(CFLAGS) launcher.c -o $(BUILD_DIR)/droiddeb-launcher-x86 $(LDFLAGS)
	-i686-linux-gnu-strip --strip-unneeded $(BUILD_DIR)/droiddeb-launcher-x86
	cp $(BUILD_DIR)/droiddeb-launcher-x86 $(JNILIBS_BASE)/x86/libdroiddeb_launcher.so
	chmod 0755 $(JNILIBS_BASE)/x86/libdroiddeb_launcher.so
	@echo "Installed Universal Multi-ABI launchers (arm64-v8a, armeabi-v7a, x86_64, x86)"

sha256: $(TARGET)
	sha256sum $(TARGET)

clean:
	rm -rf $(BUILD_DIR)
