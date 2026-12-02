# kotlinx.serialization ships its own consumer rules; keep our models' serializers explicitly too.
-keepclassmembers @kotlinx.serialization.Serializable class ca.gibert.podcastplayer.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class ca.gibert.podcastplayer.**$$serializer { *; }

# XmlPullParser implementation is provided by the platform.
-dontwarn org.xmlpull.v1.**
-dontwarn org.kxml2.**
