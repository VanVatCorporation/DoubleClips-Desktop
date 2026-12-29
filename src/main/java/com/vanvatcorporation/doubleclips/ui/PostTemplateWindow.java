package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.i18n.I18n;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.TemplateGroupEditor;
import com.vanvatcorporation.doubleclips.TemplateGrouping;
import com.vanvatcorporation.doubleclips.TemplatePackager;
import com.vanvatcorporation.doubleclips.TemplateProjectZip;
import com.vanvatcorporation.doubleclips.auth.AuthRepository;
import com.vanvatcorporation.doubleclips.helper.android.AlertDialog;
import com.vanvatcorporation.doubleclips.helper.android.Context;
import javafx.animation.Interpolator;
import javafx.animation.TranslateTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TextField;
import javafx.scene.control.TextArea;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;
import javafx.scene.media.MediaView;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class PostTemplateWindow extends Stage {

    private final StackPane cardContainer;
    private VBox step1, step2, step3, step4;

    private final TextField titleInput;
    private final TextArea descriptionInput;
    private javafx.scene.control.CheckBox allowCommentsBox;
    private javafx.scene.control.CheckBox allowEditBox;
    /** "Edit with my resources": the project itself goes up too, so viewers can open it from the preview. Needs allowEditBox. */
    private final javafx.scene.control.CheckBox shareProjectBox = new javafx.scene.control.CheckBox(I18n.t("Edit with my resources"));
    private final Label shareProjectHint = new Label();
    private final ProgressBar progressBar;
    private final Label progressLabel;
    private final Label successTemplateIdText;

    /** Back from the progress step: only once the upload is over, so it can't be started twice. */
    private final Button uploadBackBtn = new Button(I18n.t("<- Back"));

    private MediaPlayer mediaPlayer;
    private MediaView mediaView;
    
    private boolean isProcessing = false;

    private final String ffmpegCommand;
    /** Where a template is posted. */
    private static String serverUrl = "https://app.vanvatcorp.com/doubleclips/api/post-template";

    private final TemplatePackager.Draft draft;
    private final List<String> previewFilePaths;

    // Grouping (iOS: PostTemplateView.groupSwitch). Nothing is changed in the project: it only goes into what is posted.
    private final List<TemplateGrouping.Item> groupItems;
    private final javafx.scene.control.CheckBox groupBox = new javafx.scene.control.CheckBox(I18n.t("Group the same clip"));
    private final Label groupHint = new Label();
    private final Label customGroupState = new Label();
    private final Button customGroupBtn = new Button();
    /** What the author made in the Custom group window; null = the automatic grouping. */
    private String[] customGroups;

    private final String defaultTitle;
    /** The project the template comes from, and its timeline as it was exported. */
    private final String projectPath;
    private final String projectTimelineJson;

    public static void show(Stage owner, String ffmpegCommand, TemplatePackager.Draft draft, List<String> previewFilePaths, String defaultTitle,
                            String projectPath, String projectTimelineJson) {
        PostTemplateWindow win = new PostTemplateWindow(owner, ffmpegCommand, draft, previewFilePaths, defaultTitle, projectPath, projectTimelineJson);
        win.show();
    }

    private PostTemplateWindow(Stage owner, String ffmpegCommand, TemplatePackager.Draft draft, List<String> previewFilePaths, String defaultTitle,
                            String projectPath, String projectTimelineJson) {
        this.ffmpegCommand = ffmpegCommand;
        this.draft = draft;
        this.groupItems = TemplateGrouping.items(draft.timelineJson);
        this.previewFilePaths = previewFilePaths;
        this.defaultTitle = defaultTitle;
        this.projectPath = projectPath;
        this.projectTimelineJson = projectTimelineJson;

        setTitle(I18n.f("Upload Template — %s", defaultTitle));
        if (owner != null) {
            initOwner(owner);
        }
        initModality(Modality.NONE);
        setWidth(600);
        setHeight(800);
        setMinWidth(480);
        setMinHeight(600);

        StackPane root = new StackPane();
        root.setStyle("-fx-background-color: #1a1a1a;");

        cardContainer = new StackPane();

        // --- STEP 1: Video Preview ---
        step1 = new VBox(16);
        step1.setPadding(new Insets(24));
        step1.setAlignment(Pos.TOP_LEFT);

        Label step1Title = new Label(I18n.t("Preview Template"));
        step1Title.setStyle("-fx-font-size: 20px; -fx-font-weight: bold; -fx-text-fill: white;");

        StackPane mediaContainer = new StackPane();
        mediaContainer.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        mediaContainer.setMinSize(0, 0);
        mediaContainer.setPrefSize(0, 0);
        VBox.setVgrow(mediaContainer, Priority.ALWAYS);
        mediaContainer.setStyle("-fx-background-color: #000000; -fx-background-radius: 8;");
        
        setupPreview(mediaContainer);

        Button nextBtn = new Button(I18n.t("Next"));
        nextBtn.getStyleClass().addAll("button-primary", "button-large");
        nextBtn.setMaxWidth(Double.MAX_VALUE);
        nextBtn.setOnAction(e -> {
            if (mediaPlayer != null) mediaPlayer.pause();
            goToStep(step1, step2);
        });

        Button cancelBtn1 = new Button(I18n.t("Cancel"));
        cancelBtn1.getStyleClass().add("button-transparent");
        cancelBtn1.setMaxWidth(Double.MAX_VALUE);
        cancelBtn1.setOnAction(e -> closeWindow());

        step1.getChildren().addAll(step1Title, mediaContainer, nextBtn, cancelBtn1);

        // --- STEP 2: Project Form ---
        step2 = new VBox(16);
        step2.setTranslateX(1000);
        step2.setPadding(new Insets(24));
        step2.setAlignment(Pos.TOP_LEFT);

        Label step2Title = new Label(I18n.t("Edit Details"));
        step2Title.setStyle("-fx-font-size: 20px; -fx-font-weight: bold; -fx-text-fill: white;");

        titleInput = new TextField();
        titleInput.setPromptText(I18n.t("Template title..."));
        titleInput.setText(defaultTitle != null ? defaultTitle : "");
        titleInput.setPrefHeight(45);
        titleInput.setStyle("-fx-background-radius: 8;");

        descriptionInput = new TextArea();
        descriptionInput.setPromptText(I18n.t("Add description..."));
        descriptionInput.setPrefHeight(100);
        descriptionInput.setWrapText(true);
        descriptionInput.setStyle("-fx-background-radius: 8;");

        Button uploadBtn = new Button(I18n.t("Upload template"));
        uploadBtn.getStyleClass().addAll("button-primary", "button-large");
        uploadBtn.setMaxWidth(Double.MAX_VALUE);
        uploadBtn.setOnAction(e -> handleUpload());

        Button backBtn2 = new Button(I18n.t("Back"));
        backBtn2.getStyleClass().add("button-transparent");
        backBtn2.setMaxWidth(Double.MAX_VALUE);
        backBtn2.setOnAction(e -> {
            goToStep(step2, step1);
            if (mediaPlayer != null) mediaPlayer.play();
        });

        allowCommentsBox = new javafx.scene.control.CheckBox(I18n.t("Let viewers comment"));
        allowCommentsBox.setSelected(true);
        allowCommentsBox.setStyle("-fx-text-fill: white;");
        allowEditBox = new javafx.scene.control.CheckBox(I18n.t("Let viewers edit this template"));
        allowEditBox.setSelected(true);
        allowEditBox.setStyle("-fx-text-fill: white;");

        step2.getChildren().addAll(step2Title, titleInput, descriptionInput, buildGroupSection(), allowCommentsBox, allowEditBox,
                buildShareProjectSection(), uploadBtn, backBtn2);

        // --- STEP 3: Progress View ---
        step3 = new VBox(24);
        step3.setTranslateX(1000);
        step3.setPadding(new Insets(32));
        step3.setAlignment(Pos.CENTER);

        Label step3Title = new Label(I18n.t("Uploading Template..."));
        step3Title.setStyle("-fx-font-size: 20px; -fx-font-weight: bold; -fx-text-fill: white;");

        progressBar = new ProgressBar(0);
        progressBar.setMaxWidth(Double.MAX_VALUE);
        progressBar.setPrefHeight(20);

        progressLabel = new Label(I18n.t("Uploading... 0%"));
        progressLabel.getStyleClass().add("text-muted");


        Button backBtn = uploadBackBtn;
        backBtn.getStyleClass().addAll("button-primary", "button-large");
        backBtn.setMaxWidth(200);
        backBtn.setOnAction(e -> goToStep(step3, step2));

        step3.getChildren().addAll(step3Title, progressBar, progressLabel, backBtn);

        // --- STEP 4: Success Flow ---
        step4 = new VBox(20);
        step4.setTranslateX(1000);
        step4.setPadding(new Insets(32));
        step4.setAlignment(Pos.CENTER);

        FontIcon successIcon = new FontIcon(MaterialDesignC.CHECK_CIRCLE_OUTLINE);
        successIcon.setIconSize(80);
        successIcon.setIconColor(javafx.scene.paint.Color.web("#34C759"));

        Label step4Title = new Label(I18n.t("Upload Completed!"));
        step4Title.setStyle("-fx-font-size: 22px; -fx-font-weight: bold; -fx-text-fill: white;");
        successTemplateIdText = new Label(I18n.t("Template ID: ..."));
        successTemplateIdText.setAlignment(Pos.CENTER);
        successTemplateIdText.getStyleClass().add("text-muted");

        Button doneBtn = new Button(I18n.t("Done"));
        doneBtn.getStyleClass().addAll("button-primary", "button-large");
        doneBtn.setMaxWidth(200);
        doneBtn.setOnAction(e -> closeWindow());

        step4.getChildren().addAll(successIcon, step4Title, successTemplateIdText, doneBtn);

        // Add all to container
        cardContainer.getChildren().addAll(step1, step2, step3, step4);
        root.getChildren().add(cardContainer);

        Scene scene = new Scene(root);
        scene.getStylesheets().add(DoubleClipsDesktop.class.getResource("/style.css").toExternalForm());
        setScene(scene);
        
        setOnCloseRequest(e -> {
            if (isProcessing) {
                e.consume(); // Prevent closing if uploading
            } else {
                cleanupMedia();
            }
        });
    }

    private void setupPreview(StackPane mediaContainer) {
        if (previewFilePaths != null && !previewFilePaths.isEmpty()) {
            for (String path : previewFilePaths) {
                if (path.endsWith(".mp4")) {
                    File file = new File(path);
                    if (file.exists()) {
                        Media media = new Media(file.toURI().toString());
                        mediaPlayer = new MediaPlayer(media);
                        mediaView = new MediaView(mediaPlayer);
                        mediaView.setPreserveRatio(true);
                        
                        mediaView.fitWidthProperty().bind(mediaContainer.widthProperty());
                        mediaView.fitHeightProperty().bind(mediaContainer.heightProperty());

                        mediaContainer.getChildren().add(mediaView);
                        mediaPlayer.setAutoPlay(true);
                        mediaPlayer.setCycleCount(MediaPlayer.INDEFINITE);
                        break;
                    }
                } else if (path.endsWith(".png")) {
                    File file = new File(path);
                    if (file.exists()) {
                        ImageView imageView = new ImageView(new Image(file.toURI().toString()));
                        imageView.setPreserveRatio(true);
                        imageView.fitWidthProperty().bind(mediaContainer.widthProperty());
                        imageView.fitHeightProperty().bind(mediaContainer.heightProperty());
                        mediaContainer.getChildren().add(imageView);
                    }
                }
            }
        }
    }

    private void goToStep(VBox from, VBox to) {
        double width = getWidth();
        double targetX = (cardContainer.getChildren().indexOf(to) > cardContainer.getChildren().indexOf(from)) ? -width : width;
        animateSwipe(from, to, targetX, 0);
    }

    private void animateSwipe(VBox out, VBox in, double outTargetX, double inTargetX) {
        TranslateTransition ttOut = new TranslateTransition(Duration.millis(250), out);
        ttOut.setToX(outTargetX);
        ttOut.setInterpolator(Interpolator.EASE_BOTH);
        TranslateTransition ttIn = new TranslateTransition(Duration.millis(250), in);
        ttIn.setToX(inTargetX);
        ttIn.setInterpolator(Interpolator.EASE_BOTH);
        ttOut.play();
        ttIn.play();
    }

    private void handleUpload() {
        if (AuthRepository.getInstance().getCurrentUser() == null) {
            new AlertDialog.Builder().setTitle(I18n.t("Login required")).setMessage(I18n.t("Please login to post template")).create().show();
            return;
        }
        setProcessing(true);
        progressBar.setProgress(0);
        progressLabel.setStyle("");
        goToStep(step2, step3);

        uploadTemplate();
    }



    /** The child of "Let viewers edit this template": greyed out and off without it. Off by default, because it shares the author's media. */
    private VBox buildShareProjectSection() {
        shareProjectBox.setStyle("-fx-text-fill: white;");
        shareProjectHint.setText(I18n.t("People can open a copy of this project from the preview, with its photos, videos and sounds."));
        shareProjectHint.setWrapText(true);
        shareProjectHint.setMinHeight(Region.USE_PREF_SIZE);
        shareProjectHint.getStyleClass().add("text-muted");
        VBox section = new VBox(4, shareProjectBox, shareProjectHint);
        section.setPadding(new Insets(0, 0, 0, 28));
        section.disableProperty().bind(allowEditBox.selectedProperty().not());
        allowEditBox.selectedProperty().addListener((o, was, on) -> { if (!on) shareProjectBox.setSelected(false); });

        Thread sizing = new Thread(() -> {
            try {
                TemplateProjectZip.Contents contents = TemplateProjectZip.collect(projectPath, projectTimelineJson);
                String text = I18n.f("People can open a copy of this project from the preview, with its photos, videos and sounds. Adds about %s to the upload.",
                        megabytes(contents.bytes));
                String lost = contents.missing.isEmpty() ? "" : " " + I18n.f("Missing files that will be left out: %s", String.join(", ", contents.missing));
                Platform.runLater(() -> shareProjectHint.setText(text + lost));
            } catch (java.io.IOException | RuntimeException e) {
                // the hint stays without a size; the upload reports the real problem
            }
        }, "template-project-size");
        sizing.setDaemon(true);
        sizing.start();
        return section;
    }

    private static String megabytes(long bytes) {
        double mb = bytes / 1_000_000.0;
        return mb < 10 ? String.format(java.util.Locale.US, "%.1f MB", Math.max(0.1, mb)) : Math.round(mb) + " MB";
    }

    /** "Group the same clip", what it comes to, and the way into Custom group. */
    private VBox buildGroupSection() {
        groupBox.setSelected(true);
        groupBox.setStyle("-fx-text-fill: white;");
        groupBox.setOnAction(e -> refreshGrouping());
        groupHint.setWrapText(true);
        groupHint.setMinHeight(Region.USE_PREF_SIZE);
        groupHint.getStyleClass().add("text-muted");

        Label name = new Label(I18n.t("Custom group"));
        name.setStyle("-fx-font-weight: bold;");
        customGroupState.getStyleClass().add("text-muted");
        FontIcon icon = new FontIcon(org.kordamp.ikonli.materialdesign2.MaterialDesignV.VIEW_GRID_OUTLINE);
        Region gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox row = new HBox(12, icon, new VBox(2, name, customGroupState), gap, new FontIcon(MaterialDesignC.CHEVRON_RIGHT));
        row.setAlignment(Pos.CENTER_LEFT);
        customGroupBtn.setGraphic(row);
        customGroupBtn.setContentDisplay(javafx.scene.control.ContentDisplay.GRAPHIC_ONLY);
        customGroupBtn.setMaxWidth(Double.MAX_VALUE);
        customGroupBtn.setAccessibleText(I18n.t("Custom group"));
        row.prefWidthProperty().bind(customGroupBtn.widthProperty().subtract(26));
        customGroupBtn.setOnAction(e -> TemplateCustomGroupWindow.show(this, groupItems, draft.slotMedia, customGroups, groups -> {
            customGroups = groups;
            refreshGrouping();
        }));
        refreshGrouping();
        return new VBox(8, groupBox, groupHint, customGroupBtn);
    }

    private boolean canGroup() { return groupItems.size() > 1; }

    /** What is posted: no groups with the switch off, else the author's, else the automatic ones. */
    private TemplateGrouping.Result grouping() {
        String[] labels = !canGroup() || !groupBox.isSelected() ? new String[groupItems.size()]
                : customGroups != null ? customGroups : TemplateGrouping.automatic(groupItems);
        return TemplateGrouping.apply(draft.timelineJson, labels);
    }

    private void refreshGrouping() {
        TemplateGrouping.Result result = grouping();
        if (!canGroup()) groupBox.setSelected(false);
        groupBox.setDisable(!canGroup());
        customGroupBtn.setDisable(!canGroup() || !groupBox.isSelected());
        int total = groupItems.size();
        groupHint.setText(!canGroup() ? I18n.t("Only one clip can be replaced, so there is nothing to group.")
                : !groupBox.isSelected() ? I18n.f("Every clip is its own slot: %d to fill one by one.", total)
                : result.groupCount == 0 ? I18n.t("No photo or piece of a video is used twice. Use Custom group to put clips together yourself.")
                : I18n.f(result.slotCount == 1
                        ? "Clips in a group share one slot. People pick that media once, then can still change single clips. That makes %d slot to fill first instead of %d."
                        : "Clips in a group share one slot. People pick that media once, then can still change single clips. That makes %d slots to fill first instead of %d.",
                        result.slotCount, total));
        customGroupState.setText(customGroups == null ? I18n.t("Automatic")
                : I18n.f(result.groupCount == 1 ? "Edited by you · %d group" : "Edited by you · %d groups", result.groupCount));
    }

    private void uploadTemplate() {
        List<TemplatePackager.PostFile> previewFiles = new ArrayList<>();
        if (previewFilePaths != null) {
            for (String path : previewFilePaths) {
                File file = new File(path);
                previewFiles.add(new TemplatePackager.PostFile(file, file.getName()));
            }
        }

        String templateTitle = titleInput.getText().trim().toString();
        String templateDesc = descriptionInput.getText().trim().toString();

        if (templateTitle.isEmpty()) {
            templateTitle = defaultTitle;
        }
        if (templateDesc.isEmpty()) {
            templateDesc = defaultTitle;
        }

        Map<String, String> field = new HashMap<>();
        field.put("accountUsername", AuthRepository.getInstance().getCurrentUser().getUsername());
        field.put("accountPassword", "********");
        field.put("templateTitle", templateTitle);
        field.put("templateDescription", templateDesc);
        // Either can be absent (never both): the timeline is the template for apps that read it, the FFmpeg command for the
        // ones that only know that.
        if (ffmpegCommand != null && !ffmpegCommand.isEmpty()) field.put("ffmpegCommand", ffmpegCommand);
        field.put("templateTimelineJson", grouping().timelineJson);
        field.put("templateTotalClips", String.valueOf(draft.replaceableCount));
        field.put("commentsEnabled", allowCommentsBox.isSelected() ? "true" : "false");
        field.put("editable", allowEditBox.isSelected() ? "true" : "false");
        boolean shareProject = allowEditBox.isSelected() && shareProjectBox.isSelected();
        field.put("editWithResources", shareProject ? "true" : "false");

        if (!shareProject) {
            sendTemplate(field, previewFiles, null);
            return;
        }
        // The project is packed first (off the UI thread: it can be big), then it goes up with the rest.
        final String projectTitle = templateTitle;
        progressLabel.setText(I18n.t("Packing your project..."));
        Thread packing = new Thread(() -> {
            File zip = null;
            try {
                zip = File.createTempFile("template-project", ".zip");
                zip.deleteOnExit();
                TemplateProjectZip.Contents contents = TemplateProjectZip.collect(projectPath, projectTimelineJson);
                int[] shown = {-1};
                TemplateProjectZip.write(contents, projectTitle, zip, fraction -> {
                    int percent = (int) (fraction * 100);
                    if (percent != shown[0]) {
                        shown[0] = percent;
                        Platform.runLater(() -> progressBar.setProgress(percent / 100.0));
                    }
                    return true;
                });
                File ready = zip;
                Platform.runLater(() -> {
                    progressBar.setProgress(0);
                    sendTemplate(field, previewFiles, ready);
                });
            } catch (java.io.IOException | RuntimeException e) {
                if (zip != null) zip.delete();
                Platform.runLater(() -> {
                    setProcessing(false);
                    progressLabel.setText(I18n.f("Your project couldn't be packed: %s", String.valueOf(e.getMessage())));
                    progressLabel.setStyle("-fx-text-fill: red;");
                });
            }
        }, "template-project-zip");
        packing.setDaemon(true);
        packing.start();
    }

    /** @param projectZip the packed project (deleted when the upload is over), or null */
    private void sendTemplate(Map<String, String> field, List<TemplatePackager.PostFile> previewFiles, File projectZip) {
        progressLabel.setText(I18n.t("Uploading template..."));

        ExportWindow.uploadTemplateNecessityItems(
                new Context(),
                serverUrl,
                field,
                draft.contentFiles,
                previewFiles,
                projectZip,
                new ExportWindow.UploadCallback() {
                    @Override
                    public void onProgress(int progress) {
                        Platform.runLater(() -> {
                            progressBar.setProgress(progress / 100.0);
                            progressLabel.setText(I18n.f("Uploading... %s%%", progress));
                        });
                    }

                    @Override
                    public void onResult(boolean success, String result) {
                        if (projectZip != null) projectZip.delete();
                        Platform.runLater(() -> {           // called on the network thread
                            setProcessing(false);
                            if (!success) {
                                progressLabel.setText(I18n.f("Failed to upload: %s", result));
                                progressLabel.setStyle("-fx-text-fill: red;");
                                return;
                            }
                            try {
                                JsonObject json = JsonParser.parseString(result).getAsJsonObject();
                                successTemplateIdText.setText(I18n.f("Template ID: %s", json.get("templateId").getAsString()));
                                goToStep(step3, step4); // Move to Step 4
                            } catch (RuntimeException e) {
                                progressLabel.setText(I18n.t("Uploaded successfully, but couldn't parse response."));
                            }
                        });
                    }
                });
    }

    private void setProcessing(boolean processing) {
        this.isProcessing = processing;
        uploadBackBtn.setDisable(processing);
    }

    private void cleanupMedia() {
        if (mediaPlayer != null) {
            mediaPlayer.stop();
            mediaPlayer.dispose();
            mediaPlayer = null;
        }
    }

    private void closeWindow() {
        if (!isProcessing) {
            cleanupMedia();
            close();
        }
    }
}
