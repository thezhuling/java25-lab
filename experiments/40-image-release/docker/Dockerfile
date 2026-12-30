# B and C. The context is a directory with application.jar, jvm.options and, for C, app.aot.
#
#   docker build --target app    -t orders:1-plain .     B: extracted, one layer per rate of change
#   (run that image once with -XX:AOTCacheOutput=/tmp/app.aot, send it requests, stop it, copy the file out)
#   docker build --target cached -t orders:1 .           C: the same layers, plus the cache

# A digest and not only a tag: the cache is only good for exactly this JVM.
ARG BASE=eclipse-temurin:25-jre@sha256:9d77fb5aea608a432ba5d27f56955e785b8f7f2f646672f702d1c662d4de556c

FROM ${BASE} AS extract
WORKDIR /build
COPY application.jar ./
RUN java -Djarmode=tools -jar application.jar extract --layers --destination out

FROM ${BASE} AS app
WORKDIR /application
# What rarely changes comes first. The files stay owned by root, the service can only read them.
COPY --from=extract /build/out/dependencies/ ./
COPY --from=extract /build/out/spring-boot-loader/ ./
COPY --from=extract /build/out/snapshot-dependencies/ ./
COPY jvm.options ./
COPY --from=extract /build/out/application/ ./
# A number and not a name, so that Kubernetes can verify runAsNonRoot.
USER 10001
EXPOSE 8080
# A JSON array: java is process 1 and gets the SIGTERM of docker stop.
ENTRYPOINT ["java", "@jvm.options", "-jar", "application.jar"]

FROM app AS cached
COPY app.aot ./
# Not AOTMode=on: a cache that does not fit must slow the service down, not stop it.
ENTRYPOINT ["java", "@jvm.options", "-XX:AOTCache=app.aot", "-jar", "application.jar"]
