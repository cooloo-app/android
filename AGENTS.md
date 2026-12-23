# AGENTS.md

## Overview

`cooloo-app/android` is the native Android client for cooloo Protocol 3.

## Crypto Parity Rule

`app/src/main/cpp/{noise_xx.c,noise_xx.h,monocypher.c,monocypher.h}` must remain byte-identical to `client/src/client/noise_xx.{c,h}` and `client/vendor/monocypher.{c,h}`.
Run `bash scripts/check_vendor_sync.sh` after any C change.

## Build & Test Commands

- Build host JNI for JVM tests: `bash scripts/build_host_jni.sh`
- Run unit tests (including Noise KAT & live `coolood` integration test when `../server/coolood` is present): `./gradlew testDebugUnitTest`
- Lint & APK build: `./gradlew lintDebug assembleDebug assembleRelease`

## Protocol Notes

- Default server: `123.206.215.121:4222`
- Noise_XX prologue: `cooloo-v2`
- Always confirm `IDENTITY` immediately after greeting (`COOLOO 3 <nick|->`) so mirror credentials do not fail with `ERR identity-required`.
- Protocol lines end with `\n` only (`\r` and `\0` are rejected by `coolood`).
