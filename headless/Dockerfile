FROM --platform=linux/amd64 eclipse-temurin:25-jdk-noble

RUN apt-get update && apt-get install -y --no-install-recommends \
		xvfb xauth unzip rsync curl ca-certificates \
		mesa-vulkan-drivers libvulkan1 libgl1-mesa-dri libegl1 libgl1 \
		libx11-6 libxext6 libxrender1 libxtst6 libxi6 libxrandr2 libxcursor1 libxxf86vm1 libxinerama1 libxss1 libxkbcommon0 \
		libasound2t64 libpulse0 libfreetype6 \
	&& rm -rf /var/lib/apt/lists/*

ARG GRADLE_VERSION=9.8.2
RUN curl -fsSL -o /tmp/gradle.zip https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip \
	&& unzip -q /tmp/gradle.zip -d /opt && rm /tmp/gradle.zip \
	&& ln -s /opt/gradle-${GRADLE_VERSION}/bin/gradle /usr/local/bin/gradle

ENV LIBGL_ALWAYS_SOFTWARE=1 \
	GRADLE_USER_HOME=/gradle \
	SDL_AUDIODRIVER=dummy
WORKDIR /work
COPY run.sh /usr/local/bin/sightbuild-gametest
ENTRYPOINT ["sightbuild-gametest"]
