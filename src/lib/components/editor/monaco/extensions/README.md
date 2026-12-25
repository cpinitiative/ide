# VS Code extensions

Copies of the files that we need from two extensions. `../extensions.ts` registers them.

| Directory     | Extension                                                                                  | Version | License |
| ------------- | ------------------------------------------------------------------------------------------ | ------- | ------- |
| `vim`         | [VSCodeVim](https://github.com/VSCodeVim/Vim)                                              | 1.33.1  | MIT     |
| `huacat-pink` | [Huacat Pink Theme](https://marketplace.visualstudio.com/items?itemName=huacat.pink-theme) | 1.1.2   | MIT     |

## Updating VSCodeVim

Download `vim-<version>.vsix` from its [releases](https://github.com/VSCodeVim/Vim/releases). It is a zip file:

```sh
curl -fLO https://github.com/VSCodeVim/Vim/releases/download/v1.33.1/vim-1.33.1.vsix
unzip vim-1.33.1.vsix -d vsix
cp vsix/extension/{package.json,LICENSE.txt} vim/
cp vsix/extension/dist/extensionWeb.js vim/extensionWeb.js.txt
```

The code is unchanged. Its name ends in `.txt` so that Vite, ESLint and svelte-check don't treat it as our source: VS Code downloads and runs it as it is.

## Updating Huacat Pink Theme

Its `.vsix` comes from the marketplace. Copy `package.json` and `LICENSE.txt`, and `themes/pink-theme-color-theme.json` as `theme.json`. We don't use the dark theme that `package.json` also lists.
