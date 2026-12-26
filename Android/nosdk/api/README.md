# What Android has

The tests run on a computer's Java, which knows more than Android. The first APK passed all of them and crashed on a phone, because Android has no `LambdaMetafactory.metafactory`. So the build now reads the finished APK, and stops if its code

- has any `invoke-custom` call or method handle, or
- names a class, method or field that is neither in the APK nor in `android-api.txt`, or
- names one that is newer than Android 8, with no reason in `exceptions.txt`.

The check runs in `gradle :apk:apk`. It can't see what an existing method does differently on a phone.

## When it stops the build

First look whether the code should use something else. If it is right, make the list again:

```
gradle :apk:apkNeeds
npm pack @nativescript/types-android@9.2.1
mkdir -p /tmp/types && tar xzf nativescript-types-android-9.2.1.tgz -C /tmp/types
python3 api/update.py build/apk/needs.txt /tmp/types/package/lib/android/android-platform-21-37-merged.d.ts
```

The last command prints what it doesn't know. The typings are made from Google's own `android.jar` of each version, and say since when each part exists. Anything it prints needs a look at the code that uses it, and then either another way or a line with a reason in `exceptions.txt`.
