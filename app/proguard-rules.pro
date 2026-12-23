# Flatten surviving app classes into one short package after R8 renames them.
-repackageclasses a

# The prebuilt SoftEther library exports JNI symbols for this exact class and method names.
-keep class org.softether.android.SeNative {
    native <methods>;
}

-keep class org.softether.android.NativeUdp {
    native <methods>;
}

# The default AndroidViewModel factory invokes this constructor reflectively.
-keepclassmembers class org.softether.android.BrowserModel {
    public <init>(android.app.Application);
}
