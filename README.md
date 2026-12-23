# 👋🧩 Morphe Patches template

Template repository for Morphe Patches.

## ❓ About

Patches for apps I like.

<!-- TODO: Update this about section with a brief introduction/summary about this repo and what it offers. -->

### How to use these patches

Click the button below, or manually add this repo url to Morphe Manager: https://github.com/mongkokman91/morphe-ai-tldr-patches

<a href="https://morphe.software/add-source?github=mongkokman91/morphe-ai-tldr-patches">
  <img src=".github/assets/add-to-morphe.svg" alt="Add to Morphe" height="48">
</a>

## 🩹 Patches list

<!-- PATCHES_START -->
> **[v1.1.1](https://github.com/mongkokman91/morphe-ai-tldr-patches/releases/tag/v1.1.1)**&nbsp;&nbsp;&middot;&nbsp;&nbsp;`main`&nbsp;&nbsp;&middot;&nbsp;&nbsp;**4 patches** across **4 apps**&nbsp;&nbsp;&middot;&nbsp;&nbsp;[Full details](PATCHES.md)

| # | App | Patches | Version | Package |
|---|---|---|---|---|
| 1 | [**Reddit**](PATCHES.md#reddit-comredditfrontpage) | 1 | `2026.40.0` | [`com.reddit.frontpage`](https://play.google.com/store/apps/details?id=com.reddit.frontpage) |
| 2 | [**Reddit (Morphe clone)**](PATCHES.md#reddit-morphe-clone-comredditfrontpagemorphe) | 1 | `2026.40.0` | [`com.reddit.frontpage.morphe`](https://play.google.com/store/apps/details?id=com.reddit.frontpage.morphe) |
| 3 | [**YouTube**](PATCHES.md#youtube-comgoogleandroidyoutube) | 1 | `21.35.448` | [`com.google.android.youtube`](https://play.google.com/store/apps/details?id=com.google.android.youtube) |
| 4 | [**YouTube (Morphe)**](PATCHES.md#youtube-morphe-appmorpheandroidyoutube) | 1 | `21.35.448` | [`app.morphe.android.youtube`](https://play.google.com/store/apps/details?id=app.morphe.android.youtube) |
<!-- PATCHES_END -->

### 🛠️ Building locally

- Run `./gradlew buildAndroid`
- The built patches .mpp file is found in `patches/build/libs/patches-*.mpp`
- Patch the mpp file using [Morphe-Desktop](https://github.com/MorpheApp/morphe-desktop)
  like any other patch bundle.

See the [Morphe documentation](https://github.com/MorpheApp/morphe-documentation) for more information.

## 📜 License

UserXYZ Patches are licensed under the [GNU General Public License v3.0](LICENSE)
