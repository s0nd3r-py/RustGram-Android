/**
 * This is the source code of Cherrygram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 *
 * Modified for RustGram: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.text.Html;
import android.text.InputFilter;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableString;
import android.view.View;
import android.view.inputmethod.EditorInfo;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BotWebViewVibrationEffect;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.ui.Cells.EditTextCell;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

import uz.unnarsx.cherrygram.chats.gemini.network.ApiClient;
import uz.unnarsx.cherrygram.chats.gemini.network.ModelInfo;
import uz.unnarsx.cherrygram.core.configs.CherrygramMessagesConfig;
import uz.unnarsx.cherrygram.core.helpers.CGResourcesHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public class GeminiPreferencesEntry extends BaseCGPreferencesEntry {

    private final int geminiModelsListButton = 1;
    private final int geminiProxyModeButton = 2;
    private final int geminiProxyTypeButton = 3;

    private EditTextCell geminiApiKeyField;
    private EditTextCell geminiModelNameField;
    private EditTextCell geminiSystemPromptField;
    private EditTextCell geminiProxyAddressField;
    private EditTextCell geminiProxyPortField;
    private EditTextCell geminiProxyUserField;
    private EditTextCell geminiProxyPasswordField;
    private EditTextCell geminiBaseUrlField;

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.CP_GeminiAI_Header);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_Gemini;
    }

    @Override
    public View createView(Context context) {
        final CherrygramMessagesConfig settings = CherrygramMessagesConfig.INSTANCE;
        geminiApiKeyField = createCompactField(context, getString(R.string.RG_CompactEnterKey),
                fieldValue(geminiApiKeyField, settings.getGeminiApiKey().trim()),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, EditorInfo.IME_ACTION_NEXT);
        geminiModelNameField = createCompactField(context, getString(R.string.RG_CompactEnterModel),
                fieldValue(geminiModelNameField, settings.getGeminiModelName().trim()),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, EditorInfo.IME_ACTION_NEXT);
        String prompt = settings.getGeminiSystemPrompt();
        geminiSystemPromptField = createField(context, getString(R.string.RG_CompactPromptHint),
                fieldValue(geminiSystemPromptField, prompt.trim().isEmpty() ? "" : prompt),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
                EditorInfo.IME_ACTION_NONE);
        geminiBaseUrlField = createCompactField(context, "https://", fieldValue(geminiBaseUrlField, settings.getGeminiBaseUrl()),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, EditorInfo.IME_ACTION_DONE);
        if (geminiProxyAddressField != null || settings.getGeminiProxyMode() == CherrygramMessagesConfig.GEMINI_PROXY_CUSTOM) {
            createProxyFields(context);
        }
        return super.createView(context);
    }

    // Retain the draft and cursor when the list is rebound or the proxy type changes.
    private static String fieldValue(EditTextCell previous, String saved) {
        return previous == null ? saved : previous.getText().toString();
    }

    private void createProxyFields(Context context) {
        final CherrygramMessagesConfig settings = CherrygramMessagesConfig.INSTANCE;
        int port = settings.getGeminiProxyPort();
        geminiProxyAddressField = createCompactField(context, getString(R.string.UseProxyAddress),
                fieldValue(geminiProxyAddressField, settings.getGeminiProxyAddress()),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, EditorInfo.IME_ACTION_NEXT);
        geminiProxyPortField = createField(context, getString(R.string.UseProxyPort),
                fieldValue(geminiProxyPortField, port > 0 ? String.valueOf(port) : ""),
                InputType.TYPE_CLASS_NUMBER, EditorInfo.IME_ACTION_NEXT);
        geminiProxyUserField = createField(context, getString(R.string.UseProxyUsername),
                fieldValue(geminiProxyUserField, settings.getGeminiProxyUser()),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, EditorInfo.IME_ACTION_NEXT);
        geminiProxyPasswordField = createField(context, getString(R.string.UseProxyPassword),
                fieldValue(geminiProxyPasswordField, settings.getGeminiProxyPassword()),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, EditorInfo.IME_ACTION_NEXT);
        geminiProxyAddressField.setDivider(true);
        geminiProxyPortField.setDivider(true);
        geminiProxyUserField.setDivider(true);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.CP_GeminiAI_API_Key)));
        items.add(SettingsHelper.asCustomWithBackground(geminiApiKeyField, LayoutHelper.WRAP_CONTENT).slug("apiKeyField"));
        items.add(UItem.asShadow(advice(R.string.RG_CompactGetKey)));
        items.add(UItem.asHeader(getString(R.string.CP_GeminiAI_Model)));
        items.add(SettingsHelper.asCustomWithBackground(geminiModelNameField, LayoutHelper.WRAP_CONTENT).slug("modelName"));
        items.add(UItem.asButton(geminiModelsListButton, R.drawable.msg_list, getString(R.string.CP_GeminiAI_Model_Selector)).accent());
        items.add(UItem.asShadow(advice(R.string.RG_CompactModelHelp)));
        items.add(UItem.asHeader(getString(R.string.CP_GeminiAI_System_Prompt)));
        items.add(SettingsHelper.asCustomWithBackground(geminiSystemPromptField, LayoutHelper.WRAP_CONTENT).slug("systemPrompt"));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.CP_GeminiAI_Temperature)));
        items.add(
                UItem.asIntSlideView(
                        1,
                        1,
                        CherrygramMessagesConfig.INSTANCE.getGeminiTemperatureValue(),
                        10,
                        val -> String.format(Locale.US, "%.1f", val / 10f),
                        CherrygramMessagesConfig.INSTANCE::setGeminiTemperatureValue
                )
                .slug("temperature")
        );
        items.add(UItem.asShadow(getString(R.string.CP_GeminiAI_Temperature_Desc)));

        int proxyMode = CherrygramMessagesConfig.INSTANCE.getGeminiProxyMode();
        if (proxyMode < 0 || proxyMode >= getProxyModeNames().size()) proxyMode = CherrygramMessagesConfig.GEMINI_PROXY_NONE;

        items.add(UItem.asHeader(getString(R.string.Proxy)));
        items.add(
                SettingsHelper.asTextDetail(
                        geminiProxyModeButton,
                        R.drawable.msg_list,
                        getString(R.string.CP_GeminiAI_Proxy_Mode),
                        getProxyModeNames().get(proxyMode)
                )
        );

        if (proxyMode == CherrygramMessagesConfig.GEMINI_PROXY_CUSTOM) {
            items.add(
                    SettingsHelper.asTextDetail(
                            geminiProxyTypeButton,
                            R.drawable.msg_list,
                            getString(R.string.CP_GeminiAI_Proxy_Type),
                            CherrygramMessagesConfig.INSTANCE.getGeminiProxyType() == CherrygramMessagesConfig.GEMINI_PROXY_HTTP ? "HTTP" : "SOCKS5"
                    )
            );

            if (geminiProxyAddressField == null) createProxyFields(getContext());
            items.add(SettingsHelper.asCustomWithBackground(geminiProxyAddressField, LayoutHelper.WRAP_CONTENT).slug("proxyAddress"));
            items.add(SettingsHelper.asCustomWithBackground(geminiProxyPortField, LayoutHelper.WRAP_CONTENT).slug("proxyPort"));
            items.add(SettingsHelper.asCustomWithBackground(geminiProxyUserField, LayoutHelper.WRAP_CONTENT).slug("proxyUser"));
            items.add(SettingsHelper.asCustomWithBackground(geminiProxyPasswordField, LayoutHelper.WRAP_CONTENT).slug("proxyPassword"));
        }
        items.add(UItem.asShadow(getString(R.string.CP_GeminiAI_Proxy_Desc)));

        items.add(UItem.asHeader(getString(R.string.CP_GeminiAI_Base_URL)));
        items.add(SettingsHelper.asCustomWithBackground(geminiBaseUrlField, LayoutHelper.WRAP_CONTENT)
                .slug("baseUrl")
        );
        items.add(UItem.asShadow(getString(R.string.RG_CompactServerInfo)));
    }

    @Override
    public void onFragmentDestroy() {
        if (geminiApiKeyField != null) doOnDone();
        super.onFragmentDestroy();
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == geminiModelsListButton) {
            if (geminiApiKeyField.getText().toString().trim().isEmpty()) {
                AndroidUtilities.shakeViewSpring(geminiApiKeyField);
                BotWebViewVibrationEffect.APP_ERROR.vibrate();
                return;
            }

            doOnDone();
            final EditTextCell requestedFor = geminiApiKeyField;

            ApiClient.fetchModels(
                    getContext(),
                    getResourceProvider(),
                    CherrygramMessagesConfig.INSTANCE.getGeminiApiKey(),
                    models -> AndroidUtilities.runOnUIThread(() -> {
                        if (isFinished || isPaused() || getParentActivity() == null || requestedFor != geminiApiKeyField || models.isEmpty()) return;

                        ArrayList<String> modelShortTitleArray = new ArrayList<>();
                        ArrayList<String> modelFullTitleArray = new ArrayList<>();
                        ArrayList<String> modelDescriptionArray = new ArrayList<>();

                        for (ModelInfo model : models) {
                            modelShortTitleArray.add(model.name.replace("models/", ""));
                            modelFullTitleArray.add(model.displayName);
                            modelDescriptionArray.add(model.description);
                        }

                        PopupHelper.show(getString(R.string.CP_GeminiAI_Model), modelFullTitleArray, modelDescriptionArray, modelShortTitleArray.indexOf(CherrygramMessagesConfig.INSTANCE.getGeminiModelName()), getContext(), i -> {
                            CherrygramMessagesConfig.INSTANCE.setGeminiModelName(modelShortTitleArray.get(i));
                            geminiModelNameField.setText(modelShortTitleArray.get(i));
                        }, getResourceProvider());
                    })
            );
        } else if (item.id == geminiProxyModeButton) {
            PopupHelper.show(getProxyModeNames(), getString(R.string.CP_GeminiAI_Proxy_Mode), CherrygramMessagesConfig.INSTANCE.getGeminiProxyMode(), getContext(), i -> {
                doOnDone();
                CherrygramMessagesConfig.INSTANCE.setGeminiProxyMode(i);
                updateRows(true);
            }, getResourceProvider());
        } else if (item.id == geminiProxyTypeButton) {
            PopupHelper.show(new ArrayList<>(Arrays.asList("SOCKS5", "HTTP")), getString(R.string.CP_GeminiAI_Proxy_Type), CherrygramMessagesConfig.INSTANCE.getGeminiProxyType(), getContext(), i -> {
                doOnDone();
                CherrygramMessagesConfig.INSTANCE.setGeminiProxyType(i);
                updateRows(true);
            }, getResourceProvider());
        }
    }

    private ArrayList<String> getProxyModeNames() {
        return new ArrayList<>(Arrays.asList(
                getString(R.string.MenuProxyDisabled),
                getString(R.string.CP_GeminiAI_Proxy_Telegram),
                getString(R.string.CP_GeminiAI_Proxy_Custom)
        ));
    }

    private EditTextCell createCompactField(Context context, String hint, String text, int inputType, int action) {
        EditTextCell field = createField(context, hint, text, inputType, action);
        field.editText.setFilters(getInputFilter());
        return field;
    }

    private EditTextCell createField(Context context, String hint, String text, int inputType, int action) {
        boolean multiline = (inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0;
        boolean secret = (inputType & InputType.TYPE_MASK_VARIATION) == InputType.TYPE_TEXT_VARIATION_PASSWORD;
        EditTextCell field = new EditTextCell(context, hint, multiline, false, -1, getResourceProvider());
        field.editText.setInputType(inputType);
        field.editText.setImeOptions(action | (secret ? EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING : 0));
        if (secret) field.editText.setSaveEnabled(false);
        if (multiline) field.editText.setMaxLines(5);
        field.setText(text);
        if (action == EditorInfo.IME_ACTION_DONE) {
            field.editText.setOnEditorActionListener((v, actionId, event) -> {
                if (actionId == EditorInfo.IME_ACTION_DONE) doOnDone();
                return false;
            });
        }
        return field;
    }

    private InputFilter[] getInputFilter() {
        InputFilter filter = (source, start, end, dest, dstart, dend) -> {
            for (int i = start; i < end; i++) {
                if (Character.isWhitespace(source.charAt(i))) {
                    return "";
                }
            }
            return null;
        };
        return new InputFilter[] { filter };
    }

    private void doOnDone() {
        CherrygramMessagesConfig.INSTANCE.setGeminiApiKey(geminiApiKeyField.getText().toString());
        CherrygramMessagesConfig.INSTANCE.setGeminiModelName(geminiModelNameField.getText().toString());
        CherrygramMessagesConfig.INSTANCE.setGeminiSystemPrompt(geminiSystemPromptField.getText().toString());

        if (geminiProxyAddressField != null) {
            CherrygramMessagesConfig.INSTANCE.setGeminiProxyAddress(geminiProxyAddressField.getText().toString());
            CherrygramMessagesConfig.INSTANCE.setGeminiProxyPort(Utilities.parseInt(geminiProxyPortField.getText().toString()));
            CherrygramMessagesConfig.INSTANCE.setGeminiProxyUser(geminiProxyUserField.getText().toString());
            CherrygramMessagesConfig.INSTANCE.setGeminiProxyPassword(geminiProxyPasswordField.getText().toString());
        }

        CherrygramMessagesConfig.INSTANCE.setGeminiBaseUrl(geminiBaseUrlField.getText().toString());
    }

    private CharSequence advice(int label) {
        Spannable link = new SpannableString(Html.fromHtml(getString(label), Html.FROM_HTML_MODE_LEGACY));
        return CGResourcesHelper.INSTANCE.getUrlNoUnderlineText(link);
    }

}
