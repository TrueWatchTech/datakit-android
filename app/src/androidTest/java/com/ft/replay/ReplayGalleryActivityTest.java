package com.ft.replay;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.Espresso.pressBack;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.scrollTo;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom;
import static androidx.test.espresso.matcher.ViewMatchers.isDescendantOfA;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withContentDescription;
import static androidx.test.espresso.matcher.ViewMatchers.withParent;
import static androidx.test.espresso.matcher.ViewMatchers.withTagKey;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.CoreMatchers.allOf;
import static org.hamcrest.CoreMatchers.endsWith;
import static org.hamcrest.CoreMatchers.is;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ScrollView;

import androidx.compose.ui.platform.ComposeView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.espresso.ViewInteraction;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.ft.sdk.sessionreplay.ImagePrivacy;
import com.ft.sdk.sessionreplay.R;
import com.ft.sdk.sessionreplay.TextAndInputPrivacy;
import com.ft.sdk.sessionreplay.TouchPrivacy;
import com.ft.webview.TCWebView;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicReference;

@RunWith(AndroidJUnit4.class)
public class ReplayGalleryActivityTest {
    @Test
    public void nativeGalleryOpensAndReturnsFromImageAndPrivacyScenes() {
        try (ActivityScenario<ReplayGalleryActivity> ignored = ActivityScenario.launch(ReplayGalleryActivity.class)) {
            int title = com.ft.R.string.session_replay_gallery;
            onView(withText(title)).check(matches(isDisplayed()));
            checkMenu(12, false);

            openScene("Native images and scaling");
            ViewInteraction hero = onView(withContentDescription("Switch large image"));
            Bitmap original = displayedBitmap(hero);
            hero.perform(click());
            assertNotSame(original, displayedBitmap(hero));
            hero.perform(click());
            assertSame(original, displayedBitmap(hero));
            pressBack();
            onView(withText(title)).check(matches(isDisplayed()));

            openScene("Privacy overrides");
            for (ImagePrivacy privacy : ImagePrivacy.values()) {
                onView(withTagKey(R.id.ft_image_privacy, is((Object) privacy.toString())))
                        .check(matches(isAssignableFrom(ImageView.class)));
            }
            int textPrivacy = R.id.ft_text_and_input_privacy;
            onView(withText("DEMO-042")).check(matches(withTagKey(textPrivacy,
                    is((Object) TextAndInputPrivacy.MASK_ALL_INPUTS.toString()))));
            onView(withText("Public label B")).check(matches(allOf(
                    withTagKey(textPrivacy, is((Object) TextAndInputPrivacy.MASK_SENSITIVE_INPUTS.toString())),
                    isDescendantOfA(withTagKey(textPrivacy, is((Object) TextAndInputPrivacy.MASK_ALL.toString()))))));
            onView(withTagKey(R.id.ft_hidden, is((Object) true)))
                    .check(matches(withTagKey(R.id.ft_touch_privacy,
                            is((Object) TouchPrivacy.HIDE.toString()))));
            pressBack();
            onView(withText(title)).check(matches(isDisplayed()));
        }
    }

    @Test
    public void hybridScenesLoadReplayPageInTheirOwnContainers() {
        checkReplayPage("webview", WebView.class);
        checkReplayPage("webview-x5", TCWebView.class);
    }

    private static void checkReplayPage(String scene, Class<? extends View> type) {
        Intent intent = new Intent(ApplicationProvider.getApplicationContext(), ReplayGalleryActivity.class)
                .putExtra("scene", scene);
        try (ActivityScenario<ReplayGalleryActivity> ignored = ActivityScenario.launch(intent)) {
            ViewInteraction page = onView(isAssignableFrom(type)).check(matches(isDisplayed()));
            // Espresso does not wait for the WebView renderer. The local title needs no network or SDK.
            AtomicReference<String> title = new AtomicReference<>();
            long deadline = SystemClock.elapsedRealtime() + 5000;
            do {
                page.check((view, missing) -> {
                    if (missing != null) throw missing;
                    title.set(view instanceof TCWebView
                            ? ((TCWebView) view).getTitle() : ((WebView) view).getTitle());
                });
                if ("Replay routes".equals(title.get())) break;
                SystemClock.sleep(50);
            } while (SystemClock.elapsedRealtime() < deadline);
            assertEquals(scene, "Replay routes", title.get());
            if (type == TCWebView.class) {
                page.check((view, missing) -> {
                    if (missing != null) throw missing;
                    TCWebView tencent = (TCWebView) view;
                    Log.i("ReplayGalleryTest", "X5 extension present = " + (tencent.getX5WebViewExtension() != null)
                            + ", platform WebView = " + (tencent.getView() instanceof WebView));
                });
            }
        }
    }

    @Test
    public void composeGalleryOpensAndReturnsFromInteropScene() {
        Intent intent = ReplayGalleryActivity.composeIntent(ApplicationProvider.getApplicationContext());
        try (ActivityScenario<ReplayGalleryActivity> ignored = ActivityScenario.launch(intent)) {
            int title = com.ft.R.string.session_replay_compose_gallery;
            onView(withText(title)).check(matches(isDisplayed()));
            checkMenu(6, true);

            openScene("Compose scrolling and interop");
            onView(isAssignableFrom(ComposeView.class)).check(matches(isDisplayed()));
            onView(withText("AndroidView · Native text"))
                    .check(matches(isDescendantOfA(isAssignableFrom(ComposeView.class))));
            pressBack();
            onView(withText(title)).check(matches(isDisplayed()));
        }
    }

    private static void checkMenu(int expectedCount, boolean compose) {
        // The list is fully inflated, including rows below the fold.
        onView(withParent(isAssignableFrom(ScrollView.class))).check((view, missing) -> {
            if (missing != null) throw missing;
            ViewGroup menu = (ViewGroup) view;
            assertEquals(expectedCount, menu.getChildCount());
            for (int index = 0; index < menu.getChildCount(); index++) {
                String label = ((Button) menu.getChildAt(index)).getText().toString();
                assertEquals(label, compose, label.contains("Compose"));
            }
        });
    }

    private static void openScene(String title) {
        // Menu labels include an ordinal. Reach scenes by name so that new rows can be inserted.
        onView(withText(endsWith(title))).perform(scrollTo(), click());
        onView(withText(title)).check(matches(isDisplayed()));
    }

    private static Bitmap displayedBitmap(ViewInteraction image) {
        AtomicReference<Bitmap> bitmap = new AtomicReference<>();
        image.check((view, missing) -> {
            if (missing != null) throw missing;
            bitmap.set(((BitmapDrawable) ((ImageView) view).getDrawable()).getBitmap());
        });
        return bitmap.get();
    }
}
