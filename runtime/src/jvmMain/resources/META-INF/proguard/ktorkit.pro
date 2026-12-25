# KtorKIT consumer rules. R8 and the Android Gradle Plugin apply this file automatically;
# with standalone ProGuard, pass it with -include.
#
# It is intentionally free of -keep rules. KtorKIT needs none:
#   - create<T>() is replaced at compile time by a direct call to the generated
#     Impl constructor, so no class is looked up by name;
#   - generated bodies call RequestBuilder and the kotlinx.serialization serializers
#     directly, so a shrinker sees every reference;
#   - the annotations (@GET, @Path, ...) are read by the compiler plugin only and never
#     at run time, so they may be stripped.
# Renaming, shrinking and optimising KtorKIT and the interfaces that use it is safe.
#
# integration-tests/jvm-consumer proves this on every build: it shrinks and obfuscates a
# consumer with only its entry point kept, then runs it. If a change ever makes a rule
# necessary, that test fails and the rule belongs here.
#
# Your own @Serializable classes are covered by the rules kotlinx.serialization ships.
