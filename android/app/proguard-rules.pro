# kotlinx.serialization 的 serializer 由外掛產生，保留伴生物件即可
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.louishsueh.taiwantransit.** {
    *** Companion;
}
-keepclasseswithmembers class com.louishsueh.taiwantransit.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
