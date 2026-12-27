# RIME data bundled with the app

`terra_pinyin.dict.yaml` is the Terra Pinyin (地球拼音) dictionary from
https://github.com/rime/rime-terra-pinyin, unmodified, at commit
723e51bc266cf9464530c1ddedb856aa18e3da34. It is licensed under the LGPL-3.0, see [LICENSE](LICENSE).

Zhuyin input uses it because it marks the tone of each syllable, which the Luna Pinyin dictionary
in the bundled Chinese dictionary doesn't. `ChineseZhuyin.kt` copies it into RIME's user
directory.

## Shared Chinese resources

[zidian-v26.02.dict](https://dl.keyboard.futo.org/zidian-v26.02.dict) is the unmodified
[FUTO Chinese dictionary](https://keyboard.futo.tech/dictionaries?locale=zh).
SHA-256 `cd5f684b8c78991ff211f6f0169ce5186bca3d78346f479a2c406970206038e5`.
The archive includes its README and license files. FUTO credits the following data projects.

- [RIME Prelude](https://github.com/rime/rime-prelude), [Essay](https://github.com/rime/rime-essay), [Luna Pinyin](https://github.com/rime/rime-luna-pinyin) and [Stroke](https://github.com/rime/rime-stroke) under LGPL-3.0
- [Double Pinyin](https://github.com/rime/rime-double-pinyin) under GPL-3.0
- [OpenCC](https://github.com/BYVoid/OpenCC) under Apache-2.0

The keyboard unpacks the archive into RIME's shared directory during background preparation
or on first use. When updating the bundle, change the version in the filename and in
`ChineseDictionary.Asset` so existing installations pick up the new data. An imported
Chinese dictionary takes priority.

## Boshiamy

[futo_boshiamy.dict.yaml](futo_boshiamy.dict.yaml) contains the data from
[Fcitx 5.1.13](https://github.com/fcitx/fcitx5-table-extra/blob/5.1.13/tables/boshiamy.txt)
at commit `dbc7154a7f0b9fc04313160ae8066ed4d8cbc446`.
The upstream [README](https://github.com/fcitx/fcitx5-table-extra/blob/5.1.13/README)
identifies the table data as public domain. See also [Debian’s provenance notes](https://metadata.ftp-master.debian.org/changelogs/main/f/fcitx5-table-extra/fcitx5-table-extra_5.1.13-1_copyright).

The conversion removed the three Fcitx header lines and swapped each space-separated
code and character into a tab-separated RIME character and code. All 39,694 mappings
remain in the original order. The unit test reconstructs the Fcitx data and checks its
digest. No proprietary IBus data is included.

An IBus table imported in **Chinese Input Settings → Boshiamy table** overrides this
default. Choose **Use built-in Boshiamy table** to return to the Fcitx data.
