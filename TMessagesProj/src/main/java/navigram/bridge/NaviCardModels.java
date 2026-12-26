package navigram.bridge;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Versioned Server-Driven UI (SDUI) models (schema "1") for NaviGram v6.0.
 */
@Keep
public final class NaviCardModels {

    public static final String SUPPORTED_SCHEMA = "1";

    private NaviCardModels() {
    }

    @Keep
    public static final class NaviAction {
        @SerializedName("label")
        public final String label;
        @SerializedName("type")
        public final String type;
        @SerializedName("payload")
        public final String payload;

        public NaviAction(String label, String type, String payload) {
            this.label = label == null ? "" : label;
            this.type = type == null ? "" : type;
            this.payload = payload == null ? "" : payload;
        }
    }

    @Keep
    public static final class NaviCard {
        @SerializedName("title")
        public final String title;
        @SerializedName("summary")
        public final String summary;
        @SerializedName("badges")
        public final List<String> badges;
        @SerializedName("actions")
        public final List<NaviAction> actions;

        public NaviCard(String title, String summary, List<String> badges, List<NaviAction> actions) {
            this.title = title == null ? "" : title;
            this.summary = summary == null ? "" : summary;
            this.badges = badges == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(badges));
            this.actions = actions == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(actions));
        }
    }

    @Keep
    public static final class NaviBridgeResponse {
        @SerializedName("ok")
        public final boolean ok;
        @SerializedName("schema")
        public final String schema;
        @SerializedName("card")
        public final NaviCard card;
        @SerializedName("data")
        public final String rawDataJson;
        public final String textReply;
        public final String errorMessage;
        public final int httpCode;

        public NaviBridgeResponse(boolean ok, String schema, NaviCard card, String rawDataJson,
                                  String textReply, String errorMessage, int httpCode) {
            this.ok = ok;
            this.schema = schema == null ? "" : schema;
            this.card = card;
            this.rawDataJson = rawDataJson == null ? "{}" : rawDataJson;
            this.textReply = textReply == null ? "" : textReply;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
            this.httpCode = httpCode;
        }

        public static NaviBridgeResponse error(String message, int httpCode) {
            return new NaviBridgeResponse(false, SUPPORTED_SCHEMA, null, "{}", "", message, httpCode);
        }
    }
}
