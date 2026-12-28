# Build stage
FROM amazoncorretto:21 AS build
WORKDIR /build

# Install Maven
RUN yum update -y && yum install -y wget tar gzip
# The archive keeps old versions. The number is the SHA-512 that Apache publishes beside the file
RUN wget https://archive.apache.org/dist/maven/maven-3/3.9.6/binaries/apache-maven-3.9.6-bin.tar.gz -P /tmp
RUN echo "706f01b20dec0305a822ab614d51f32b07ee11d0218175e55450242e49d2156386483b506b3a4e8a03ac8611bae96395fd5eec15f50d3013d5deed6d1ee18224  /tmp/apache-maven-3.9.6-bin.tar.gz" | sha512sum -c -
RUN tar xf /tmp/apache-maven-3.9.6-bin.tar.gz -C /opt
RUN ln -s /opt/apache-maven-3.9.6/bin/mvn /usr/bin/mvn

# Verify Maven version
RUN mvn --version

# Copy pom.xml first for better layer caching
COPY pom.xml .

# Copy source code
COPY src ./src

# Run Maven build
RUN mvn clean install -DskipTests

# Runtime stage - use smaller JRE image
FROM amazoncorretto:21-alpine

# Looks inside finished videos and reads WebP pictures
RUN apk add --no-cache ffmpeg && ffmpeg -version && ffprobe -version

# Set working directory
WORKDIR /app

# Copy only the built JAR from the build stage
COPY --from=build /build/target/*.jar application.jar

# Expose the application port
EXPOSE 8080

# Run the application. The container needs at least 3 GB: Java takes up to 60%, the rest is for ffmpeg and for
# Java itself. ffmpeg takes about 350 MB for one 4K film (measured), several can run at once, and larger films are refused.
# Without memory the server ends, so that it is started again instead of staying up half dead.
# Bodies that arrive slowly hold no real thread any more (SlowBodies). The number of real threads, usually 256, is only a second
# wall, for example against many people who read their answers slowly.
ENTRYPOINT ["java", "-Djdk.virtualThreadScheduler.maxPoolSize=1000", "-XX:MaxRAMPercentage=60", "-XX:+ExitOnOutOfMemoryError", "-jar", "application.jar"]
