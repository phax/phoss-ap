#!/bin/bash
#
# Copyright (C) 2026 Philip Helger (www.helger.com)
# philip[at]helger[dot]com
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#         http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

# Usage: build-all.sh [version]
#   version  The released version to build - default: 0.14.0
if [ $# -gt 1 ]; then
  echo "Usage: $0 [version]" >&2
  exit 2
fi
version=${1:-0.14.0}

#echo Docker login
#echo "$DOCKER_TOKEN" | docker login -u "$DOCKER_USER" --password-stdin

echo Starting buildx
docker buildx rm phoss-ap
set -e
docker buildx create --name phoss-ap --driver docker-container

docker buildx build --platform=linux/amd64 --push --pull --build-arg VERSION=$version -t phelger/phoss-ap:$version -t phelger/phoss-ap:latest -f ../Dockerfile ..
docker buildx build --platform=linux/arm64 --push --pull --build-arg VERSION=$version -t phelger/phoss-ap-arm64:$version -t phelger/phoss-ap-arm64:latest -f ../Dockerfile ..
