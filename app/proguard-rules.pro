# ML Kit creates these by name. Its own rule keeps the classes but not their
# constructors, and without them the scanner crashes when it opens.
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
