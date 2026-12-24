# Code shrinking (R8) for the release build. The libraries ship their own keep rules; these are
# the app's.

# Keep real class and method names. Crash logs and error reports are read as they are, with no
# mapping file to hand, and WorkManager finds queued jobs after an update by their class names.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# Jsoup can use RE2/J for regular expressions when an app adds it. This one does not.
-dontwarn com.google.re2j.**
