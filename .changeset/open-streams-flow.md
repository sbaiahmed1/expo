---
"expo-modules-core": patch
---

Fix streamed responses without a `Content-Length` being held until the stream ends on Android in development builds with the network inspector.
