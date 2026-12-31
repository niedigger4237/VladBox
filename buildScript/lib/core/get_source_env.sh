# Both ROOT and embedded VPN consume this exact reviewed NF-Core commit.
export NF_CORE_REPO="https://github.com/niedigger4237/NieFigger-Core.git"
export NF_CORE_COMMIT="cf646ed96baeeb8dac15f6f904745892551c6ba6"
# Exclusive to the experimental branch on GitHub Actions.
if [[ "${GITHUB_REPOSITORY:-}" == niedigger4237/VladBox &&
      "${GITHUB_REF:-}" == refs/heads/experiment/wireguard-handshake-detour ]]; then
  export NF_CORE_COMMIT="f072b2c3f8024948ee8909763f40bc1c7302c867"
  export NF_HD3_EMBEDDED=1
elif [[ "${GITHUB_REPOSITORY:-}" == niedigger4237/VladBox &&
        "${GITHUB_REF:-}" == refs/heads/experiment/masque-handshake-detour ]]; then
  export NF_CORE_COMMIT="3bc8bd8e1972c7b9c16b5c6709ff10ebae54eeb2"
  export NF_HD3_EMBEDDED=1
else
  export NF_HD3_EMBEDDED=0
fi
export SING_BOX_TAG="v1.14.6-extended-2.7.4"
export SING_BOX_COMMIT="ec8956ae07d2c0103b19d56b02f0c798e802a68b"
export GOMOBILE_REVISION="17d6af34f6bd6d7e1e428e0c652c8b54a46bda4f"
export GO_MIN_VERSION="1.26.12"
export UTLS_COMMIT="89a07ad380e263f7c3b406a3f7beb2a70dea263c"
export COMMIT_LIBNEKO="1c47a3af71990a7b2192e03292b4d246c308ef0b"
NF_APP_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd -P)"
export NF_CORE_CHECKOUT="$NF_APP_ROOT/../nf-core-december-$NF_CORE_COMMIT"
export NF_CORE_SOURCE="$NF_CORE_CHECKOUT/source"
export NF_LIBNEKO_CHECKOUT="$NF_APP_ROOT/../nf-libneko-$COMMIT_LIBNEKO"
