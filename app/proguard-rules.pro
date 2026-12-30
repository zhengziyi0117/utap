# Keep release traces readable without a separate mapping archive.
-dontobfuscate

# Protobuf Lite looks up the eCapture message fields by name at runtime.
-keep class dev.utap.proto.** extends com.google.protobuf.GeneratedMessageLite { *; }
