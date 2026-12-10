package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.i18n.I18n;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.vanvatcorporation.doubleclips.DoubleClipsDesktop;
import com.vanvatcorporation.doubleclips.auth.AuthRepository;
import com.vanvatcorporation.doubleclips.helper.IOHelper;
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
    private final ProgressBar progressBar;
    private final Label progressLabel;
    private final Label successTemplateIdText;

    private MediaPlayer mediaPlayer;
    private MediaView mediaView;
    
    private boolean isProcessing = false;

    private final String ffmpegCommand;
    private final int totalClip;
    private final List<String> videoFilePaths;
    private final List<String> previewFilePaths;
    private String templateTimelinePath;
    private final String defaultTitle;

    public static void show(Stage owner, String ffmpegCommand, int totalClip, List<String> videoFilePaths, List<String> previewFilePaths, String templateTimelinePath, String defaultTitle) {
        PostTemplateWindow win = new PostTemplateWindow(owner, ffmpegCommand, totalClip, videoFilePaths, previewFilePaths, templateTimelinePath, defaultTitle);
        win.show();
    }

    private PostTemplateWindow(Stage owner, String ffmpegCommand, int totalClip, List<String> videoFilePaths, List<String> previewFilePaths, String templateTimelinePath, String defaultTitle) {
        this.ffmpegCommand = ffmpegCommand;
        this.totalClip = totalClip;
        this.videoFilePaths = videoFilePaths;
        this.previewFilePaths = previewFilePaths;
        this.templateTimelinePath = templateTimelinePath;
        this.defaultTitle = defaultTitle;

        setTitle("Upload Template — " + defaultTitle);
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

        step2.getChildren().addAll(step2Title, titleInput, descriptionInput, allowCommentsBox, allowEditBox, uploadBtn, backBtn2);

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


        Button backBtn = new Button(I18n.t("<- Back"));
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
        setProcessing(true);
        goToStep(step2, step3);

        uploadTemplate();
    }



    private void uploadTemplate() {
        if (AuthRepository.getInstance().getCurrentUser() == null) {
            new AlertDialog.Builder().setTitle(I18n.t("Login required")).setMessage(I18n.t("Please login to post template")).create().show();

            return;
        }

        List<File> videoFiles = new ArrayList<>();
        if (videoFilePaths != null) {
            for (String path : videoFilePaths) {
                videoFiles.add(new File(path));
            }
        }

        List<File> previewFiles = new ArrayList<>();
        if (previewFilePaths != null) {
            for (String path : previewFilePaths) {
                previewFiles.add(new File(path));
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
        field.put("ffmpegCommand", ffmpegCommand);
        // Either can be absent (never both): the timeline is the template for apps that read it, the FFmpeg command for the
        // ones that only know that.
        if (ffmpegCommand != null && !ffmpegCommand.isEmpty()) field.put("ffmpegCommand", ffmpegCommand);
        if (templateTimelinePath != null) {
            String timelineJson = IOHelper.readFromFile(templateTimelinePath);
            if (timelineJson != null && !timelineJson.isEmpty()) field.put("templateTimelineJson", timelineJson);
        }
        field.put("templateTotalClips", String.valueOf(totalClip));
        field.put("commentsEnabled", allowCommentsBox.isSelected() ? "true" : "false");
        field.put("editable", allowEditBox.isSelected() ? "true" : "false");


        progressLabel.setText(I18n.t("Uploading template..."));

        ExportWindow.uploadTemplateNecessityItems(
                new Context(),
                "https://app.vanvatcorp.com/doubleclips/api/post-template",
                field,
                videoFiles,
                previewFiles,
                new ExportWindow.UploadCallback() {
                    @Override
                    public void onProgress(int progress) {
                        Platform.runLater(() -> {
                            progressBar.setProgress(progress / 100.0);
                            progressLabel.setText("Uploading... " + progress + "%");
                        });
                    }

                    @Override
                    public void onResult(boolean success, String result) {
                        if (success) {
                            try {
                                JsonObject json = JsonParser.parseString(result).getAsJsonObject();
                                String templateId = json.get("templateId").getAsString();

                                goToStep(step3, step4); // Move to Step 4
                                Platform.runLater(() -> {
                                    successTemplateIdText.setText("Template ID: " + templateId);
                                });
                                setProcessing(false);
                            } catch (Exception e) {
                                progressLabel.setText(I18n.t("Uploaded successfully, but couldn't parse response."));
                            }
                        } else {
                            Platform.runLater(() -> {
                                setProcessing(false);
                                progressLabel.setText("Failed to upload: " + result);
                                progressLabel.setStyle("-fx-text-fill: red;");
                            });
                        }
                    }
                });
    }

    // Dummy Upload Function
    private void uploadTemplateNecessityItems(String title, String description) {
        new Thread(() -> {
            try {
                // Simulate multipart upload process
                for (int i = 0; i <= 100; i += 10) {
                    Thread.sleep(200);
                    final int progress = i;
                }
                
                // Simulate success payload
                Platform.runLater(() -> {
                });
            } catch (InterruptedException e) {
                e.printStackTrace();
            }
        }).start();
    }

    private void setProcessing(boolean processing) {
        this.isProcessing = processing;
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
