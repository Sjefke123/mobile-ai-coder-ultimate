# Third-party notices
* **llama.cpp** (https://github.com/ggml-org/llama.cpp), MIT License, Copyright (c) 2023-2026 The ggml authors. Bundled as the prebuilt `libllamaserver.so` (arm64, CPU) used for on-device models.
* **Qwen2.5-Coder** models (Alibaba Cloud / Qwen team) are downloaded by the user's device from Hugging Face at runtime; see each model card for its license (0.5B/1.5B/3B variants: Apache-2.0 / Qwen license as published).
* JGit (EDL), OkHttp (Apache-2.0), kotlinx.serialization / coroutines (Apache-2.0), AndroidX / Compose (Apache-2.0).
* **stable-diffusion.cpp** (https://github.com/leejet/stable-diffusion.cpp), MIT License. Bundled as `libsd.so` (arm64, CPU) for on-device picture generation. Stable Diffusion model weights are downloaded by the user from Hugging Face and have their own licenses (see the model cards).
* **Eclipse Temurin / OpenJDK 21.0.5** (https://adoptium.net), GPL-2.0 with Classpath Exception. A reduced Java runtime is included in the desktop downloads; its licence texts are in `runtime/legal`. Source: https://github.com/adoptium/jdk21u.
* **OpenJFX 21.0.5** (https://openjfx.io), GPL-2.0 with Classpath Exception. Not included; the desktop app downloads it from Maven Central for its own window when no Chrome-like browser is present.
* **llama.cpp for the desktop app**: not included; the official release is downloaded from GitHub when the user installs a local model (MIT License).
* **Apache PDFBox** (desktop app, reads text from PDF attachments), Apache License 2.0.
