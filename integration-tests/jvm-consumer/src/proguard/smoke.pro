# Rules of the smoke "application" itself: the entry point is the only thing it keeps.
# Everything KtorKIT needs must come from the rules its runtime jar ships.
-keep class smoke.SmokeKt {
    public static void main(java.lang.String[]);
}

# Not KtorKIT's: kotlinx.coroutines refers to an Android-only annotation that does not
# exist on a plain JVM classpath.
-dontwarn android.annotation.SuppressLint
