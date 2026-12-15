# The photo info lists every EXIF tag ExifInterface knows, found by name through reflection (see EXIF_TAGS in Media.kt)
-keepclassmembers class androidx.exifinterface.media.ExifInterface {
    public static final java.lang.String TAG_*;
}

# WorkManager (the Immich description job) makes its Room database by name; Room's own rule for that doesn't reach it here
-keep class * extends androidx.room.RoomDatabase { <init>(); }

# SMB: smbj finds its message handlers and events by reflection (through mbassador), and its crypto comes from Bouncy Castle; all kept as they are
-keep class com.hierynomus.** { *; }
-keep class net.engio.** { *; }
-keep class org.bouncycastle.** { *; }
# parts of them that need Java classes Android lacks, never used here: Bouncy Castle's LDAP certificate store, mbassador's expression
# filters, smbj's Kerberos login
-dontwarn javax.naming.**
-dontwarn javax.el.**
-dontwarn org.ietf.jgss.**

# The tour's page calls the app's bridge by its methods' names (see TourActivity.Bridge)
-keepclassmembers class io.github.floydheld.makememories.TourActivity$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}
