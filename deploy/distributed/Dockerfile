FROM eclipse-temurin:17-jre
WORKDIR /app
ENV TZ=Asia/Shanghai
COPY app.jar /app/app.jar
ENTRYPOINT ["java","-jar","/app/app.jar"]
