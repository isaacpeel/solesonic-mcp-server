FROM amazoncorretto:27-jdk

WORKDIR /app

COPY target/solesonic-mcp-server-*.jar app.jar

EXPOSE 8181

ENTRYPOINT ["java", "-jar", "app.jar"]