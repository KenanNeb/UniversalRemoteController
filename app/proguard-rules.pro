# Key names are looked up by their enum names in keynames.json and in the database.
-keepclassmembers enum urc.core.** { *; }
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
