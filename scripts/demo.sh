#!/bin/sh
set -eu
mvn -B -ntp test-compile org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath -Dmdep.outputFile=target/demo-classpath
exec java -cp "target/test-classes:target/classes:$(cat target/demo-classpath)" io.github.AndreyKhalin.LocalDemo
