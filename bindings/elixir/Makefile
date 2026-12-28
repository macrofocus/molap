# Builds priv/molap_nif.so, the NIF of MOLAP over libmolap (run by `mix compile` through elixir_make). libmolap is:
#   - MOLAP_LIB, if set: the path of libmolap.a, or of a shared libmolap (with MOLAP_INCLUDE, the folder of molap.h);
#   - else the shared library built in the repository for this machine
#     (./gradlew :molap-api:linkReleaseSharedMacosArm64 -PnativeEnabled=true, or LinuxX64, LinuxArm64);
#   - else the archive of this platform pinned in libmolap.sha256, downloaded and checked by scripts/libmolap.sh
#     (https://www.molap.org/installers/libmolap/, or MOLAP_DOWNLOAD_URL), whose static library is linked into the NIF.
# macOS arm64, Linux x86_64 and aarch64.
HERE := $(dir $(abspath $(lastword $(MAKEFILE_LIST))))
UNAME := $(shell uname -s)
ARCH := $(shell uname -m)
ifeq ($(UNAME),Darwin)
TARGET := macosArm64
PLATFORM := darwin-arm64
SHARED := libmolap.dylib
SYSTEM_LIBS := -lc++ -lobjc -framework Foundation
else ifeq ($(ARCH),aarch64)
TARGET := linuxArm64
PLATFORM := linux-aarch64
SHARED := libmolap.so
SYSTEM_LIBS := -lstdc++ -ldl -lm -lpthread -Wl,--defsym,__cxa_demangle=Konan_cxa_demangle
else
TARGET := linuxX64
PLATFORM := linux-x86_64
SHARED := libmolap.so
SYSTEM_LIBS := -lstdc++ -ldl -lm -lpthread -Wl,--defsym,__cxa_demangle=Konan_cxa_demangle
endif
PRIV_DIR := $(if $(MIX_APP_PATH),$(MIX_APP_PATH)/priv,$(HERE)/priv)
BUILD_DIR := $(if $(MIX_APP_PATH),$(MIX_APP_PATH)/libmolap,$(HERE)/_build/libmolap)
REPOSITORY_LIB := $(abspath $(HERE)/../../api/build/bin/$(TARGET)/releaseShared/$(SHARED))

ifeq ($(MOLAP_LIB),)
ifneq ($(wildcard $(REPOSITORY_LIB)),)
MOLAP_LIB := $(REPOSITORY_LIB)
MOLAP_INCLUDE ?= $(abspath $(HERE)/../../api/include)
else
DOWNLOADED := $(shell sh $(HERE)/scripts/libmolap.sh $(PLATFORM) $(BUILD_DIR))
MOLAP_LIB := $(DOWNLOADED)/lib/libmolap.a
MOLAP_INCLUDE ?= $(DOWNLOADED)/include
endif
endif
MOLAP_INCLUDE ?= $(dir $(MOLAP_LIB))../include
ERTS_INCLUDE_DIR ?= $(shell erl -noshell -eval 'io:format("~ts/erts-~ts/include", [code:root_dir(), erlang:system_info(version)]), halt().')
NIF := $(PRIV_DIR)/molap_nif.so

CFLAGS ?= -O2 -Wall -Wextra -Wno-unused-parameter
CFLAGS += -std=c11 -fPIC -I$(ERTS_INCLUDE_DIR) -I$(MOLAP_INCLUDE)
ifeq ($(UNAME),Darwin)
LDFLAGS += -dynamiclib -undefined dynamic_lookup
else
LDFLAGS += -shared
endif
ifeq ($(suffix $(MOLAP_LIB)),.a)
LDFLAGS += $(MOLAP_LIB) $(SYSTEM_LIBS)
else
LDFLAGS += $(MOLAP_LIB) -Wl,-rpath,$(dir $(MOLAP_LIB))
endif

all: $(NIF)

$(NIF): $(HERE)/c_src/molap_nif.c $(MOLAP_INCLUDE)/molap.h $(MOLAP_LIB)
	@test -f "$(MOLAP_LIB)" || (echo "libmolap not found: set MOLAP_LIB, or build it with ./gradlew :molap-api:linkReleaseShared$(TARGET) -PnativeEnabled=true" && exit 1)
	@mkdir -p $(PRIV_DIR)
	$(CC) $(CFLAGS) $(HERE)/c_src/molap_nif.c -o $@ $(LDFLAGS)

clean:
	rm -f $(NIF)
