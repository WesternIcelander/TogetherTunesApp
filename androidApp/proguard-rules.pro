# R8 keep rules for the minified builds (the `profile` build type; release once A11 turns minification on).
# The libraries bring their own consumer rules (kotlinx.serialization, Ktor, Coil, Media3, Compose); what
# is listed here is what they don't cover.

# Line numbers in stack traces (the mapping file retraces them).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
