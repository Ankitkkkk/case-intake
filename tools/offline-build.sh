# Shared by replay.sh and start.sh from the repository root.
# Prefer an explicit JDK. Some Linux desktops still have an older java on PATH.
if [ -z "${JAVA_HOME:-}" ]; then
    for home in /usr/lib/jvm/java-21-openjdk-*; do
        if [ -x "$home/bin/javac" ]; then JAVA_HOME=$home; export JAVA_HOME; break; fi
    done
fi
java_bin=${JAVA_HOME:+$JAVA_HOME/bin/}java
javac_bin=${JAVA_HOME:+$JAVA_HOME/bin/}javac
major=$("$javac_bin" -version 2>/dev/null | awk '/^javac / {split($2,v,"."); print v[1]}')
if ! [ "${major:-0}" -ge 21 ] || ! "$java_bin" -version >/dev/null 2>&1; then
    echo 'JDK 21 or later required. Set JAVA_HOME to the JDK installation.' >&2
    exit 1
fi

# Even with -o the wrapper downloads Maven on a cold cache. Use its installed distribution directly.
offline_package() {
    distribution=$(sed -n 's|^distributionUrl=.*/\(apache-maven-[0-9.]*\)-bin.zip.*|\1|p' .mvn/wrapper/maven-wrapper.properties)
    maven=mvn
    for candidate in "${MAVEN_USER_HOME:-$HOME/.m2}/wrapper/dists/$distribution"/*/bin/mvn; do
        if [ -x "$candidate" ]; then maven=$candidate; break; fi
    done
    if ! command -v "$maven" >/dev/null; then
        echo 'Maven is missing. Run ./mvnw package once with network access.' >&2
        exit 1
    fi
    if ! log=$("$maven" -o -q -pl "$1" -am -DskipTests package 2>&1); then
        case "$log" in
            *"offline mode"*|*"has not been downloaded"*)
                echo 'Missing Maven dependencies. Run ./mvnw package once with network access.' >&2 ;;
            *) printf '%s\n' "$log" >&2 ;;
        esac
        exit 1
    fi
}
