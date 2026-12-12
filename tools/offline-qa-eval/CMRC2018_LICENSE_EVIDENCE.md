# CMRC 2018 — upstream license evidence record

Status: SOURCE DECLARED CC BY-SA 4.0 / HUMAN REVIEW PENDING / DO NOT IMPORT.

## Primary source evidence

1. Official dataset homepage: https://ymcui.com/cmrc2018/  
   The page states that CMRC 2018 is distributed under the Creative Commons Attribution-ShareAlike 4.0 license.
2. Official upstream repository: https://github.com/ymcui/cmrc2018  
   Pinned data commit: c0eb1b6ba219847457e6af3180da722bbeb656af.
3. At that exact pinned commit, the repository contains a file named LICENCE (British spelling), Git blob 3b7b82d0da2db857eda1a798dbd908ea136f07b5, 20,131 bytes. Its title is “Attribution-ShareAlike 4.0 International”.
4. The pinned README blob is e6fe1cd6b58600936cd8d4e3bc0839dc6a7714e2. Its badge URL incorrectly points to LICENSE, while the actual file path is LICENCE. This explains the earlier 404 and should not be repeated as evidence that no license file exists.

## Pinned data files

| Path | Git blob | Bytes |
|---|---|---:|
| squad-style-data/cmrc2018_train.json | cd56f7d38f6f4a6f92df2616479bbf134a37bebf | 7,408,757 |
| squad-style-data/cmrc2018_dev.json | 94c1f2df14a669b0b7b836665d6339a34df8aa97 | 3,299,139 |
| squad-style-data/cmrc2018_trial.json | 020e3559e914d23404ffc5bf9411ee52a9c38451 | 800,221 |

These values are recorded in sources.lock.json and are tied to the pinned upstream commit.

## Decision and restrictions

The official source declaration and pinned license text are now identified. This does not substitute for a project legal review. A human reviewer must assess attribution, ShareAlike obligations, the underlying content's rights and the intended use/distribution of derived evaluation artifacts, then approve the exact input SHA in a separate review record.

Until that approval exists:
- sources.lock.json remains SOURCE_DECLARED_CC_BY_SA_4.0_REVIEW_PENDING_DO_NOT_IMPORT;
- do not import real CMRC data;
- do not commit generated CMRC JSONL or derived excerpts/answers;
- do not bundle any CMRC data in an APK;
- continue using only original synthetic data for CI.

No legal opinion is expressed by this engineering evidence record.
