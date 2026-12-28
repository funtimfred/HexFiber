# NDK build for the aarch64 helper. Needs only clang from the Android NDK.
#   make            -> npu_unlock
#   make deploy     -> adb push binary + script to /data/local/tmp
NDK ?= $(ANDROID_NDK_HOME)
ifeq ($(NDK),)
NDK := $(firstword $(wildcard $(HOME)/Android/Sdk/ndk/* $(HOME)/Library/Android/sdk/ndk/*))
endif
UNAME_S := $(shell uname -s)
ifeq ($(UNAME_S),Darwin)
HOST_TAG := darwin-x86_64
else ifeq ($(OS),Windows_NT)
HOST_TAG := windows-x86_64
else
HOST_TAG := linux-x86_64
endif
CC := $(NDK)/toolchains/llvm/prebuilt/$(HOST_TAG)/bin/aarch64-linux-android29-clang
CFLAGS ?= -O2 -Wall -Wextra -fPIE
LDFLAGS ?= -pie -ldl

all: npu_unlock

npu_unlock: src/npu_unlock.c
	$(CC) $(CFLAGS) -o $@ $< $(LDFLAGS)

deploy: npu_unlock
	adb push npu_unlock script/npu-unlock.sh /data/local/tmp/

device: deploy
	adb shell "su -c 'sh /data/local/tmp/npu-unlock.sh'"

clean:
	rm -f npu_unlock

.PHONY: all deploy device clean
