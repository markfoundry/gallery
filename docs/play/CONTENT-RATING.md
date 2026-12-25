# Content rating (IARC questionnaire)

What to answer in Play Console > App content > Content rating, and why. Tags: **CONFIRMED (URL, read 25 Dec 2026)** means a page said it. **UNVERIFIED** means the page did not say it, or the text I could read was an old or partial version. The live questionnaire is behind the Console login and was not seen. The owner answers the real questions in the real form; this page says what the honest answer is for each topic.

## 1. How the process works (CONFIRMED)

From https://support.google.com/googleplay/android-developer/answer/9859655, read 25 Dec 2026:

- You start from the App content page, enter an email address that IARC will use for correspondence, choose a category, and answer the questionnaire. "Your responses will generate calculated ratings shown on the Summary page."
- You receive ratings from several authorities "no matter where you're located". They include ESRB (Americas), PEGI (Europe and Middle East), USK (Germany), ClassInd (Brazil) and a generic IARC rating for other territories. "Your app can earn different ratings in different territories."
- "Rating authorities participating in IARC may change your app's rating after a review." To appeal, use the link in the certificate email.
- A new questionnaire is needed for app updates that change content or features. (Quote trimmed by the page-reading tool; the policy page 9898843 says to "submit a new content rating questionnaire" in that case.)
- Rules from https://support.google.com/googleplay/android-developer/answer/9898843: "Apps without a content rating will be removed from the Play Store." and "Misrepresentation of your app's content may result in removal or suspension." So answer truthfully and completely.

## 2. Category to pick

The questionnaire starts by asking for a category. CONFIRMED (https://support.google.com/googleplay/android-developer/answer/6159978): the options include "Utility, Productivity, Communication, or Other". That page names media playback apps under Utility. **A photo gallery is not named as an example, so which category Google expects is UNVERIFIED.** Pick "Utility, Productivity, Communication, or Other" (the catch-all for apps that do not fit the others, per the same page's paraphrase). The Console shows the real categories; choose the one for tools or utilities. Do not pick a game or social category.

## 3. Likely answers, topic by topic

The page I could read for the question list (6159978) is a short, possibly old list: violence, sexual activity, nudity or gore sharing, language, drugs, gambling, scary elements, war. The live form also has interactive-element questions that I could not read (UNVERIFIED). Answers below follow the app's real behaviour.

| Topic | Answer | Why, from the app |
|---|---|---|
| Violence, blood and gore, scary elements, war | No | The app has no content of its own. It shows the user's own files |
| Sexual content, nudity | No | Same. The app does not provide, search for or publish such content |
| Public sharing of nudity or gore | No | The app has no public sharing |
| Language | No | No chat, comments or text feed |
| Controlled substances | No | |
| Gambling, real-money play | No | |
| Users can interact with each other | No | No accounts, no messaging, no social feed. The Share button hands a file to other apps through Android's share sheet; that is not user interaction inside this app |
| Shares the user's location | No (read the form's wording) | The app has no feature that sends the user's location to anyone. A photo's GPS tag leaves only if the user shares the file and has turned off "remove location" (the default removes it) |
| Digital purchases | No | No payments, no subscriptions, no ads |
| Unrestricted internet access | No | The app is not a browser. It downloads fixed model files from a short list of hosts after consent; any other address is refused (`net/HostPolicy.kt`) |
| User-generated content (UGC) | No | See below |

**UGC and the share sheet.** CONFIRMED (https://support.google.com/googleplay/android-developer/answer/9876937): "User-generated content (UGC) is content that users contribute to an app" and it applies to apps whose content is visible to or accessible by other users of the app (second half partly paraphrased by the page-reading tool). The page does not mention private on-device content or the Android share sheet, so whether a gallery's Share button could make it "UGC" is NOT ADDRESSED. A literal reading says no: nothing the user does is visible to other users of the app, because the app has no other users in it and no shared space. UNVERIFIED reading. If the live form asks "can users share content with others", read the sub-question: the answer is about content posted inside the app, not about handing a file to another app.

## 4. What rating to expect

No page I read states the typical rating for a gallery or photo viewer. **UNVERIFIED.** Expect the lowest (all ages) with these answers. The final rating is whatever the form calculates; the owner records the result and checks it against TARGET-AUDIENCE.md (a low content rating does not mean the app is for children).

## 5. Contact and notes

- Questionnaire email: use `<support email>`. It receives the IARC certificate.
- The ratings page of the store listing shows the rating by region. Nothing to design.
- Redo the questionnaire if the app ever gains accounts, sharing inside the app, ads, purchases or a web view.
- The app can open any photo the user owns. Play does not rate that: the rating covers what the developer provides.

## 6. Steps for the owner

1. Play Console > the app > App content > Content rating > Start.
2. Enter `<support email>`. Choose the utility or "other" category.
3. Answer every question from section 3. When a question's wording differs from the topic in the table, answer for what the app does, not what it could open.
4. Save, read the Summary page, submit.
5. Keep the certificate email.
