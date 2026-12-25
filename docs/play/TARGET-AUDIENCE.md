# Target audience and content

What to answer in Play Console > App content > Target audience and content, why the app is not for children, and how to keep the Families policy from applying. Tags: **CONFIRMED (URL, read 25 Dec 2026)** or **UNVERIFIED**. The live form is behind the Console login and was not seen.

## 1. What Play says (read 25 Dec 2026)

From https://support.google.com/googleplay/android-developer/answer/9867159 ("Manage target audience and app content settings") unless another page is named:

- **Age groups.** CONFIRMED: five and under, 6 to 8, 9 to 12, 13 to 15, 16 to 17, and 18 and over. More than one can be chosen.
- **Children trigger the Families policy.** CONFIRMED: apps with at least one target age group that includes children must comply with Google Play's Families Policy Requirements. The policy (https://support.google.com/googleplay/android-developer/answer/18977446, "Families" section): "If one of the target audiences for your app is children, you must comply with the following requirements." Its sections: app content, app functionality, Play Console answers, data practices, APIs and SDKs, AR, social features and legal compliance. A data practice rule: "You must disclose the collection of any personal and sensitive information from children in your app."
- **Teens may count as children in some places.** CONFIRMED (9867159, via the page-reading tool): for 13 to 15 the page notes the group "may be considered to include children in some locales". The 16 to 17 text carries a similar note (UNVERIFIED wording). The page does **not** say that an app aimed only at 13 and over is exempt from the Families policy (UNVERIFIED).
- **Pick only what is true.** CONFIRMED (18977446): "You should only select age groups that include both adults and children if you truly have designed your app for all ages." The page warns against ticking broad groups just to reach more users.
- **Google checks.** CONFIRMED (18977446): Google "reserves the right to conduct its own review" of whether the declared audience is accurate, and imagery or terminology that "could be considered targeting children" can affect the assessment. CONFIRMED (9867159): the store listing is part of that: "Remove any marketing elements in your store listing that may appeal to children" and "Google Play may reject your app."
- **Adults only.** CONFIRMED (9867159): for apps "only suitable or designed for an adult audience" there is a Restrict Minor Access feature, under which "users determined to be under 18 will not be able to search for, download or purchase the app". It is optional.
- **Mixed audiences.** CONFIRMED (9867159): a neutral age screen is needed so ads not suitable for children go only to older users. That text is about ads; the app shows none.
- **What a general tool app should choose.** No page says. UNVERIFIED.

## 2. Why this app is not for children

- It manages a person's whole photo library, edits and deletes files, has a Vault with a PIN and recovery code, and has an opt-in face-grouping feature. It is a tool for the owner of the phone.
- Losing the Vault PIN and recovery code loses the Vault for good. That is not a child-appropriate design.
- It has no games, characters, cartoons, rewards or child-directed copy.
- It has no accounts, ads, purchases, chat or user content from other people.
- The privacy policy says it is a general tool, not made for children.

Face grouping is also the feature most likely to draw attention to a child audience, for the biometric laws in LEGAL.md. Another reason to keep the audience adult.

## 3. Recommended answers

| Question | Answer | Reason |
|---|---|---|
| Target age groups | **18 and over** only | Lowest risk that Play treats the app as child-directed or mixed, which would bring the Families policy (CONFIRMED trigger, section 1) |
| Alternative | 16 to 17 and 18 and over | Reasonable, but the 16 to 17 note about "some locales" leaves a small chance the Console shows Families requirements. If the form then lists Families requirements, go back to 18 and over |
| Does the app appeal to children? | **No** | See section 2 |
| Restrict Minor Access | Optional. Off unless the owner wants it | It only blocks users Google determines to be under 18. Turning it on is allowed for apps designed for adults. UNVERIFIED how it affects reach |
| Ads | None | No ads SDK on the classpath |
| Families policy commitment in Data safety | No | Do not tick it |

Choosing 18 and over does not stop a teenager from installing the app unless Restrict Minor Access is on. It only says who the app is designed for.

## 4. Keep the listing and the icon adult in tone

Because Google reviews the store listing for child appeal (CONFIRMED, section 1):

- No cartoon mascot, face, or toy-like look in the icon, the feature graphic or the screenshots. The icon is being redrawn; ask for a calm, non-character mark.
- No bright "kids' app" colour scheme, no stickers or emoji-style art in screenshots. The cut-out "sticker" feature is real and may be shown once, with an ordinary object, not a character.
- No words like "kids", "family", "fun for all ages" in the title, descriptions or tags.
- The screenshots use synthetic adult-neutral photos (landscapes, objects, food, architecture). No children's faces.

## 5. Steps for the owner

1. Play Console > App content > Target audience and content > Start.
2. Select only "18 and over". Answer "No" to appealing to children.
3. Read the next screens. If any mention "Families", go back.
4. Save. Re-check this page after each listing change.
