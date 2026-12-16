# Copyright 2026 The drmaa-slurm-java authors
# Licensed under the Apache License, Version 2.0.

# Builds the JNI bridge and the test DRMAA C stub.
#
# JAVA_HOME should point to a JDK home (with include/jni.h) or to a JRE home
# (whose ../include/jni.h exists, as with JDK 8's java.home).  Maven passes
# JAVA_HOME=${java.home} automatically when it runs this Makefile.

UNAME_S := $(shell uname -s)

JAVA_HOME ?= $(shell /usr/libexec/java_home 2>/dev/null || echo /usr/lib/jvm/default-java)
CC ?= cc

OUT_DIR ?= target/native

# JDK 8 reports java.home as <jdk>/jre, so JNI headers live one level up.
ifneq ($(wildcard $(JAVA_HOME)/include/jni.h),)
  JNI_INCLUDE_ROOT := $(JAVA_HOME)
else ifneq ($(wildcard $(JAVA_HOME)/../include/jni.h),)
  JNI_INCLUDE_ROOT := $(JAVA_HOME)/..
else
  JNI_INCLUDE_ROOT := $(JAVA_HOME)
endif

ifeq ($(UNAME_S),Darwin)
  JNI_PLATFORM_HEADERS := -I$(JNI_INCLUDE_ROOT)/include/darwin
  JNI_LIB := $(OUT_DIR)/libdrmaa_jni.dylib
  STUB_LIB := $(OUT_DIR)/libdrmaa_stub.dylib
  SHARED_FLAG := -dynamiclib
  JNI_LIBS :=
  STUB_LIBS :=
else
  JNI_PLATFORM_HEADERS := -I$(JNI_INCLUDE_ROOT)/include/linux
  JNI_LIB := $(OUT_DIR)/libdrmaa_jni.so
  STUB_LIB := $(OUT_DIR)/libdrmaa_stub.so
  SHARED_FLAG := -shared
  JNI_LIBS := -ldl -lpthread
  STUB_LIBS :=
endif

JNI_HEADERS := -I$(JNI_INCLUDE_ROOT)/include $(JNI_PLATFORM_HEADERS)
CFLAGS ?= -O2
CFLAGS += -std=c99 -fPIC -Wall -Wextra $(JNI_HEADERS)
CPPFLAGS += -Inative

JNI_SOURCES := native/drmaa_loader.c native/drmaa_jni.c
STUB_SOURCE := native/test/stub_drmaa.c
JNI_HEADERS_FILES := native/drmaa_api.h native/drmaa_loader.h

.PHONY: all jni stub clean

all: jni stub

jni: $(JNI_LIB)

stub: $(STUB_LIB)

$(JNI_LIB): $(JNI_SOURCES) $(JNI_HEADERS_FILES)
	@mkdir -p $(OUT_DIR)
	$(CC) $(CPPFLAGS) $(CFLAGS) $(SHARED_FLAG) -o $@ $(JNI_SOURCES) $(JNI_LIBS)

$(STUB_LIB): $(STUB_SOURCE) native/drmaa_api.h
	@mkdir -p $(OUT_DIR)
	$(CC) $(CPPFLAGS) $(CFLAGS) $(SHARED_FLAG) -o $@ $(STUB_SOURCE) $(STUB_LIBS)

clean:
	rm -rf $(OUT_DIR)
