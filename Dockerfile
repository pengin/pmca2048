# Build environment for PMCA apps on the ILCE-7R (Android 2.3.7 / API 10).
# The SDK build-tools and the NDK are x86_64 binaries, so pin linux/amd64: on Apple
# Silicon, Docker would otherwise pick the arm64 variant of the base image.
FROM --platform=linux/amd64 eclipse-temurin:8-jdk-jammy

ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl file git unzip \
 && rm -rf /var/lib/apt/lists/*

ENV ANDROID_HOME=/opt/android-sdk
ENV GRADLE_HOME=/opt/gradle
ENV PATH=$GRADLE_HOME/bin:$PATH

# AGP 2.2.3 refuses to configure without an accepted SDK license, even though
# the packages are installed manually below.
RUN mkdir -p $ANDROID_HOME/licenses \
 && printf '\n8933bad161af4178b1185d1a37fbf41ea5269c55\nd56f5187479451eabf01fb78af6dfcb131a6481e\n24333f8a63b6825ea9c5514f83c2829b004d1fee\n' \
      > $ANDROID_HOME/licenses/android-sdk-license

# Android SDK Platform 10: android-2.3.3_r02.zip (contains android.jar for API 10).
# Build-tools 25.0.2 is what ma1co/PMCADemo's build.gradle asks for.
# jcenter is dead, so the project's build.gradle is patched by build-demo.sh.
RUN mkdir -p $ANDROID_HOME/platforms/android-10 $ANDROID_HOME/build-tools/25.0.2 \
 && curl -fsSL https://dl.google.com/android/repository/android-2.3.3_r02.zip -o /tmp/p10.zip \
 && unzip -q /tmp/p10.zip -d /tmp/p10 \
 && cp -a /tmp/p10/android-2.3.3_r02-linux/. $ANDROID_HOME/platforms/android-10/ \
 && curl -fsSL https://dl.google.com/android/repository/build-tools_r25.0.2-linux.zip -o /tmp/bt.zip \
 && unzip -q /tmp/bt.zip -d /tmp/bt \
 && cp -a /tmp/bt/android-7.1.1/. $ANDROID_HOME/build-tools/25.0.2/ \
 && rm -rf /tmp/p10 /tmp/p10.zip /tmp/bt /tmp/bt.zip

# Gradle 2.14.1, matching Android Gradle Plugin 2.2.3 used by PMCADemo.
RUN curl -fsSL https://services.gradle.org/distributions/gradle-2.14.1-bin.zip -o /tmp/gradle.zip \
 && unzip -q /tmp/gradle.zip -d /opt \
 && mv /opt/gradle-2.14.1 $GRADLE_HOME \
 && rm /tmp/gradle.zip

# NDK r10e for native libs (e.g. GBCam's gnuboy core); x86_64 host binaries only.
# ndk-build runs "file -L $SHELL" to detect a 64-bit host; unset, it falls back to
# the absent 32-bit prebuilts and reports "Cannot find make".
ENV ANDROID_NDK=/opt/android-ndk-r10e SHELL=/bin/bash
RUN curl -fsSL https://dl.google.com/android/repository/android-ndk-r10e-linux-x86_64.zip -o /tmp/ndk.zip \
 && unzip -q /tmp/ndk.zip -d /opt \
 && rm /tmp/ndk.zip

WORKDIR /workspace
CMD ["/bin/bash"]
