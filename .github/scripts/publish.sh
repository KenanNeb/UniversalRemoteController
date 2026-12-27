#!/bin/bash
# publish.sh <file name> <file> <picture folder name> <picture folder>
# Replaces one app and its pictures on the "apk" branch and keeps the other app. The branch always has a single commit,
# so old versions do not pile up.
set -e
url="https://x-access-token:$TOKEN@github.com/$GITHUB_REPOSITORY"
work=$(mktemp -d)
git clone -q --depth 1 -b apk "$url" "$work/old" || mkdir "$work/old"
mkdir "$work/new"
for f in UniversalPult.apk UniversalPult.ipa screenshots screenshots-iphone; do
  if [ "$f" != "$1" ] && [ "$f" != "$3" ] && [ -e "$work/old/$f" ]; then cp -r "$work/old/$f" "$work/new/"; fi
done
cp "$2" "$work/new/$1"; cp -r "$4" "$work/new/$3"
cd "$work/new"
echo "Files built from the main branch by GitHub Actions." > README.md
git init -q -b apk; git add .
git -c user.name="github-actions[bot]" -c user.email="41898282+github-actions[bot]@users.noreply.github.com" commit -qm "$1 built from ${GITHUB_SHA::7}"
git push -qf "$url" apk
