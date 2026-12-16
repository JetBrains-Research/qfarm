#!/usr/bin/env bash
# Pins the QFARM skill to the latest successful TeamCity build of main, after a smoke test.
# Changes nothing when the pinned build is already the latest. Run it from the repository root.
set -euo pipefail

skill=plugins/qfarm/skills/qfarm/SKILL.md
plugin=plugins/qfarm/.claude-plugin/plugin.json
tc=https://teamcity.jetbrains.com/guestAuth/app/rest/builds

build=$(curl -fsS -H 'Accept: application/json' \
  "$tc/buildType:BioLabs_QFarm,branch:main,status:SUCCESS,count:1?fields=number,revisions(revision(version)),artifacts(file(name))")
number=$(jq -r .number <<<"$build")
commit=$(jq -r '.revisions.revision[0].version' <<<"$build")
artifact=$(jq -r '.artifacts.file[].name | select(endswith(".jar"))' <<<"$build")
version=${artifact#qfarm-}
version=${version%.jar}
pinned=$(grep -o 'BioLabs_QFarm,number:[0-9]*' "$skill" | grep -o '[0-9]*$')
if (( number <= pinned )); then
  echo "Build $number is not newer than the pinned build $pinned. Nothing to do."
  exit 0
fi
git merge-base --is-ancestor "$commit" origin/main || { echo "Build $number: commit $commit is not on main."; exit 1; }
pinned_commit=$(curl -fsS -H 'Accept: application/json' \
  "$tc/buildType:BioLabs_QFarm,number:$pinned,branch:(default:any)?fields=revisions(revision(version))" |
  jq -r '.revisions.revision[0].version')

work=$(mktemp -d)
curl -fsSL -o "$work/qfarm.jar" "$tc/buildType:BioLabs_QFarm,number:$number/artifacts/content/$artifact"
sha=$(shasum -a 256 "$work/qfarm.jar" | cut -d' ' -f1)
q() { java -Duser.language=en -Duser.country=US -jar "$work/qfarm.jar" "$@"; }

# Same content as the pinned jar means that the skill's text needs no change.
curl -fsSL -o "$work/pinned.jar" "$(grep -o 'https://teamcity[^"]*\.jar' "$skill")"
same=$(python3 - "$work/pinned.jar" "$work/qfarm.jar" <<'EOF'
import hashlib, sys, zipfile
def content(path):  # the manifest holds the version and the commit, so it differs in every build
    z = zipfile.ZipFile(path)
    return {i.filename: hashlib.sha256(z.read(i)).hexdigest() for i in z.infolist() if i.filename != 'META-INF/MANIFEST.MF'}
print(str(content(sys.argv[1]) == content(sys.argv[2])).lower())
EOF
)

# Every option that the skill names must exist in the help of some command.
help=$(for c in check search validate analyze; do q "$c" --help; done)
missing=$(grep -o -- '--[a-z][a-z0-9-]*' "$skill" | sort -u |
  while read -r f; do grep -Eq -- "$f([=, ]|$)" <<<"$help" || echo "$f"; done)
if [[ -n $missing ]]; then echo "Build $number lacks options that the skill names:" $missing; exit 1; fi

# The commands of the skill run on generated data, and the jar reports the commit TeamCity built.
(
  cd "$work"
  awk 'BEGIN{srand(1); print "x0,x1,x2,x3,y"; for(i=1;i<=400;i++){for(j=0;j<4;j++)x[j]=rand();
    printf "%.5f,%.5f,%.5f,%.5f,%.4f\n",x[0],x[1],x[2],x[3],10*x[0]+5*x[1]+rand()}}' > data.csv
  q check --data data.csv --rhs y --rhs-range-percentile 80,100 > check.log
  q search --data data.csv --rhs y --rhs-range-percentile 80,100 --name smoke \
    --max-depth 2 --max-first-children 3 --max-children 3 --min-support 10 > search.log 2>&1
  q validate --data data.csv --rules results/smoke_*/log.jsonl > validate.log 2>&1
  test -s results/validation_smoke_*/validation_summary.txt
  grep -q "\"qfarm_commit\":\"$commit\"" results/smoke_*/tree.jsonl
) || { echo "Smoke test of build $number failed. Logs: $work"; exit 1; }

sed -i.bak -E \
  -e "s#BioLabs_QFarm,number:[0-9]+(,branch:\(default:any\))?/artifacts/content/qfarm-[^\"]+\.jar#BioLabs_QFarm,number:$number/artifacts/content/$artifact#" \
  -e "s/# [0-9.]+: [0-9a-f]{64}/# $version: $sha/" \
  -e "s/verified on [0-9.]+\./verified on $version./" "$skill"
old=$(jq -r .version "$plugin")
sed -i.bak "s/\"version\": \"$old\"/\"version\": \"${old%.*}.$(( ${old##*.} + 1 ))\"/" "$plugin"
rm "$skill.bak" "$plugin.bak"

echo "Pinned build $number ($artifact, $commit). Same content as the pinned jar: $same."
printf 'version=%s\nfrom=%s\nto=%s\nsame=%s\n' "$version" "$pinned_commit" "$commit" "$same" >> "${GITHUB_OUTPUT:-/dev/stdout}"
