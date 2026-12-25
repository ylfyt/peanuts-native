# Peanuts Eden convenience targets (keeps app/build.gradle untouched for clean upstream syncs).
# Override on CLI, e.g.: make dev EDEN_REV=2   or   make release STAGE=/path/to/stage

EDEN_REV    ?= 1
VERSION     ?= $(strip $(file < VERSION))-eden.$(EDEN_REV)
STAGE       ?=
ENGINE      ?= fake

# app/build.gradle requires nxAppId to match [a-z][a-z0-9]* (no hyphens).
DEV_APP_ID   = edendev
DEV_LABEL    = Peanuts Eden DEV
PROD_APP_ID  = eden
PROD_LABEL   = Peanuts Eden

COMMON_FLAGS = -PnxApp=peanuts -PnxGenericHost=true -PnxVersion=$(VERSION)
DEV_APK      = app/out/nxnative-android-peanuts-dev.apk
RELEASE_APK  = app/out/nxnative-android-peanuts.apk

ifeq ($(ENGINE),fake)
DEV_PACK_FLAGS = -PnxPackEngine=fake
else ifeq ($(ENGINE),native)
DEV_PACK_FLAGS = -PnxPackStage="$(STAGE)"
else
$(error ENGINE must be 'fake' or 'native', got '$(ENGINE)')
endif

# Use repo .env/bin when present so :nxExtFont finds fontTools.
ifneq ($(wildcard $(CURDIR)/.env/bin),)
export PATH := $(CURDIR)/.env/bin:$(PATH)
endif

.PHONY: help test dev release check-apk install

help:
	@printf "Targets:\n"
	@printf "  make test                               Run Eden, dialog, menu, and docs tests\n"
	@printf "  make dev [ENGINE=fake|native STAGE=..]  Build dev APK (%s / dev.nxnative.android.%s -> %s)\n" "$(DEV_LABEL)" "$(DEV_APP_ID)" "$(DEV_APK)"
	@printf "  make release STAGE=<dir>                Build signed release APK (%s / dev.nxnative.android.%s -> %s)\n" "$(PROD_LABEL)" "$(PROD_APP_ID)" "$(RELEASE_APK)"
	@printf "  make check-apk [APK=<path>]             Run min-API, API-31 lint, and APK-holes checks\n"
	@printf "  make install                            Install the dev APK via adb\n"

test:
	python3 -m unittest tests/test_eden.py tests/test_dialogs.py tests/test_ingame_menus.py packer/tests/test_docs.py

dev:
ifneq ($(ENGINE),fake)
	@test -n "$(STAGE)" || { echo "Usage: make dev ENGINE=native STAGE=/path/to/stage"; exit 1; }
endif
	cd app && ./gradlew :apk $(COMMON_FLAGS) -PnxAppId=$(DEV_APP_ID) -PnxLabel="$(DEV_LABEL)" $(DEV_PACK_FLAGS)
	mv -f app/out/nxnative-android-peanuts.apk "$(DEV_APK)"

release:
	@test -n "$(STAGE)" || { echo "Usage: make release STAGE=/path/to/stage (needs NX_SIGN_STORE, NX_SIGN_ALIAS, NX_SIGN_PASS)"; exit 1; }
	cd app && ./gradlew :apk $(COMMON_FLAGS) -PnxRelease=true -PnxAppId=$(PROD_APP_ID) -PnxLabel="$(PROD_LABEL)" -PnxPackStage="$(STAGE)"
	mv -f "app/out/peanuts-native-$(VERSION).apk" "$(RELEASE_APK)"

check-apk:
	$(eval APK_PATH := $(if $(APK),$(APK),$(RELEASE_APK)))
	python3 scripts/check-min-api.py "$(APK_PATH)"
	python3 packer/tests/test_android_api31.py
	python3 scripts/check-apk-holes.py "$(APK_PATH)"

install:
	adb install -r "$(DEV_APK)"
