# DEX flatten stress fixture

`StressProbe.java` is the public semantic stress fixture for `molt.dexControlFlow.flatten`.
The sample app is only the Android host/driver; it adds this directory through
`sample/app/build.gradle` and invokes `StressProbe.run()` from its `MainActivity`.

The fixture covers int/float/wide arithmetic, references, fields, arrays, new-instance,
check-cast, instance-of, invoke arguments and wide returns, move-result forms, packed and sparse
switches, throw, multiple catch handlers, try/finally, loops, fill-array-data, and methods with
many live locals/register pressure. It emits 24 deterministic `molt-stress` log labels, ending
with `run=ok`.

The host must keep the fixture and its nested types, e.g.:

```
-keep class com.example.shell.sample.StressProbe { *; }
-keep class com.example.shell.sample.StressProbe$* { *; }
```

Build the same host twice (flatten off/on) and compare the stress labels:

```
./gradlew -p sample :app:assembleGoogleRelease
# copy the transformed sample APK to /tmp/flatten-off.apk
./gradlew -p sample :app:assembleGoogleRelease -Pmolt.dexControlFlow.flatten=true
# copy the transformed sample APK to /tmp/flatten-on.apk
scripts/flatten-stress.sh /tmp/flatten-off.apk /tmp/flatten-on.apk
```

`ANDROID_SERIAL` selects the device when more than one is online. The runner does not clear the
device's global logcat; it filters the launched sample process by PID.
