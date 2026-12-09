#!/bin/sh

set -eu

# Pass --offline before the ProperDocs arguments to use cached build dependencies and metadata.
offline=
if [ "${1:-}" = "--offline" ]; then
    if [ "${GITHUB_ACTIONS:-}" = "true" ]; then
        printf '%s\n' 'GitHub Actions docs builds must refresh snapshot metadata. Remove --offline.' >&2
        exit 1
    fi
    offline=--offline
    shift
fi

# The required docs job also runs for changelog-only PRs that skip the main build.
./gradlew \
    --no-scan \
    ${offline:+"$offline"} \
    :checkRepositoryConventions \
    :internal:dokka:dokkaGenerate \
    :sample:web:wasmJsBrowserDistribution

rm -rf docs/api/
cp -r internal/dokka/build/dokka/html/ docs/api/

rm -rf docs/sample/
mkdir -p docs/sample
cp -r sample/web/build/dist/wasmJs/productionExecutable/ docs/sample/wasm/

# Markdown links inside the changelog's HTML details block need HTML anchors on the site.
sed \
    -e 's|\[\([^]]*\)\](https://chrisbanes\.github\.io/haze/migrating-2\.0/)|<a href="../migrating-2.0/">\1</a>|g' \
    -e '/^<details>$/,/^<\/details>$/ s|\[\([^]]*\)\](\(https://github\.com/[^)]*\))|<a href="\2">\1</a>|g' \
    CHANGELOG.md > docs/changelog.md

mkdir -p docs/javascripts
metadata=docs/javascripts/snapshot-metadata.xml
if [ -z "$offline" ]; then
    download=$(mktemp "${metadata}.XXXXXX")
    trap 'rm -f "$download"' EXIT
    if curl --fail --location --silent --show-error \
        --output "$download" \
        https://central.sonatype.com/repository/maven-snapshots/dev/chrisbanes/haze/haze/maven-metadata.xml; then
        mv "$download" "$metadata"
    elif [ "${GITHUB_ACTIONS:-}" = "true" ]; then
        exit 1
    fi
    rm -f "$download"
fi
if [ ! -f "$metadata" ]; then
    printf '<metadata/>\n' > "$metadata"
fi

properdocs "$@"
