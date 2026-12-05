# Сборочная среда «Хранителя»: на базе образа «Билетов» (JDK 17 + SDK) + platform 36, NDK 28.2 и Rust 1.94 (ядро LibreCrate).
FROM local/android-build:35
RUN sdkmanager "platforms;android-36" "build-tools;35.0.0" "ndk;28.2.13676358" >/dev/null
RUN apt-get update && apt-get install -y --no-install-recommends build-essential perl make pkg-config clang libclang-dev git python3 && rm -rf /var/lib/apt/lists/*
ENV CARGO_HOME=/opt/cargo RUSTUP_HOME=/opt/rustup ANDROID_NDK_HOME=/opt/android-sdk/ndk/28.2.13676358
RUN curl -fsSL https://sh.rustup.rs | sh -s -- -y --profile minimal --default-toolchain 1.94.0 \
 && /opt/cargo/bin/rustup target add aarch64-linux-android --toolchain 1.94.0
ENV PATH=/opt/cargo/bin:$PATH
