package jit.ui;

import java.nio.file.Files;
import java.nio.file.Path;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TextArea;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;

import jit.BuildInfo;
import jit.update.Installation;
import jit.update.Release;
import jit.update.UpdateChecker;
import jit.update.Version;

/**
 * Help → Check for Updates: compares this version with the latest GitHub release and, for an installed copy of
 * Jit, downloads the new package, closes Jit and lets a small script install it and start the new version.
 */
public final class UpdateDialog {
    private UpdateDialog() {
    }

    /**
     * Checks for a newer release. {@code exit} closes Jit (saving its state) once the update has been prepared.
     */
    public static void check(Window owner, Runnable exit) {
        ProgressWindow pw = new ProgressWindow(owner, "Check for Updates", "Looking for a new version of Jit on GitHub…");
        Stage progress = pw.stage;
        pw.bar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
        progress.show();
        Thread t = new Thread(() -> {
            try {
                Release latest = UpdateChecker.latest();
                Platform.runLater(() -> {
                    progress.close();
                    showResult(owner, latest, exit);
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    progress.close();
                    Dialogs.error(owner, "Check for Updates", "Could not look up the latest version of Jit:\n"
                            + ex.getMessage() + "\n\nReleases: " + UpdateChecker.RELEASES_PAGE);
                });
            }
        }, "update-check");
        t.setDaemon(true);
        t.start();
    }

    private static void showResult(Window owner, Release latest, Runnable exit) {
        Version current = Version.parse(BuildInfo.version());
        if (latest.version() == null) {
            Dialogs.error(owner, "Check for Updates", "The latest release has an unexpected version: "
                    + latest.tag());
            return;
        }
        boolean newer = current == null || latest.version().compareTo(current) > 0;
        if (!newer) {
            Dialogs.info(owner, "Jit is up to date", "You have Jit " + BuildInfo.version()
                    + ", the latest release is " + latest.version() + ".");
            return;
        }
        Installation installation = Installation.current();
        Release.Asset asset = installation.assetFor(latest);
        String problem = installation.problem();
        if (problem == null && asset == null) {
            problem = "Release " + latest.version() + " has no package for this platform ("
                    + installation.packageSuffix() + ").";
        }
        if (problem == null) {
            problem = installation.writeProblem(asset);
        }

        Dialog<ButtonType> d = new Dialog<>();
        if (owner != null) {
            d.initOwner(owner);
        }
        d.setTitle("Check for Updates");
        d.getDialogPane().getStylesheets().setAll(Theme.stylesheets());
        d.getDialogPane().getStyleClass().add("jit-dialog");
        d.setHeaderText("Jit " + latest.version() + " is available");

        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(5);
        grid.addRow(0, Ui.label("Installed", "meta-key"), Ui.label(BuildInfo.version(), "form-value"));
        grid.addRow(1, Ui.label("Latest", "meta-key"), Ui.label(latest.name(), "form-value"));
        VBox box = new VBox(12, grid);
        if (!latest.notes().isBlank()) {
            TextArea notes = new TextArea(latest.notes().strip());
            notes.setEditable(false);
            notes.setWrapText(true);
            notes.setPrefRowCount(Math.min(14, Math.max(4, notes.getText().split("\n").length + 1)));
            notes.setPrefColumnCount(64);
            box.getChildren().addAll(Ui.label("What's new", "meta-key"), notes);
        }
        Label note = new Label(problem != null ? problem
                : asset.name().toLowerCase().endsWith(".msi")
                ? "Jit will close, run the installer of the new version and start again."
                : "Jit will download " + asset.name() + sizeText(asset) + ", close, replace the files in "
                  + installation.root() + " and start again.");
        note.setWrapText(true);
        note.setMaxWidth(520);
        note.getStyleClass().add("dim-text");
        box.getChildren().add(note);
        box.setPadding(new Insets(8, 4, 0, 4));
        d.getDialogPane().setContent(box);
        d.setResizable(true);

        ButtonType install = new ButtonType("Update and Restart", ButtonBar.ButtonData.OK_DONE);
        ButtonType page = new ButtonType("Release Page", ButtonBar.ButtonData.OTHER);
        ButtonType later = new ButtonType("Later", ButtonBar.ButtonData.CANCEL_CLOSE);
        if (problem == null) {
            d.getDialogPane().getButtonTypes().add(install);
        }
        d.getDialogPane().getButtonTypes().addAll(page, later);
        ButtonType choice = d.showAndWait().orElse(later);
        if (choice == page) {
            Ui.openUrl(latest.pageUrl().isBlank() ? UpdateChecker.RELEASES_PAGE : latest.pageUrl());
        } else if (choice == install) {
            download(owner, latest, asset, installation, exit);
        }
    }

    private static String sizeText(Release.Asset asset) {
        return asset.size() > 0 ? String.format(" (%.1f MB)", asset.size() / 1048576.0) : "";
    }

    private static void download(Window owner, Release release, Release.Asset asset, Installation installation,
                                 Runnable exit) {
        ProgressWindow pw = new ProgressWindow(owner, "Updating Jit", "Downloading " + asset.name() + "…");
        Stage progress = pw.stage;
        ProgressBar bar = pw.bar;
        Label line = pw.line;
        Button cancel = new Button("Cancel");
        HBox buttons = new HBox(cancel);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        pw.box.getChildren().add(buttons);

        Thread t = new Thread(() -> {
            Path work = null;
            try {
                work = Files.createTempDirectory("jit-update-");
                Path file = work.resolve(asset.name());
                UpdateChecker.download(asset, file, p -> Platform.runLater(() ->
                        bar.setProgress(p < 0 ? ProgressBar.INDETERMINATE_PROGRESS : p)));
                Platform.runLater(() -> {
                    line.setText("Preparing the update…");
                    bar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
                    cancel.setDisable(true);
                });
                installation.install(release, file, ProcessHandle.current().pid());
                Platform.runLater(() -> {
                    progress.close();
                    exit.run();
                });
            } catch (Exception ex) {
                boolean cancelled = Thread.currentThread().isInterrupted();
                Path w = work;
                Platform.runLater(() -> {
                    progress.close();
                    if (!cancelled) {
                        Dialogs.error(owner, "Update failed", ex.getMessage() == null ? ex.toString()
                                : ex.getMessage());
                    }
                });
                if (w != null) {
                    try {
                        Installation.deleteTree(w);
                    } catch (Exception ignored) {
                        // temporary folder, cleaned up by the system
                    }
                }
            }
        }, "update-download");
        t.setDaemon(true);
        cancel.setOnAction(e -> t.interrupt());
        progress.show();
        t.start();
    }

    /** Small modal window with a line of text and a progress bar. */
    private static final class ProgressWindow {
        final Stage stage = new Stage(StageStyle.UTILITY);
        final Label line;
        final ProgressBar bar = new ProgressBar(0);
        final VBox box;

        ProgressWindow(Window owner, String title, String text) {
            if (owner != null) {
                stage.initOwner(owner);
                stage.initModality(Modality.WINDOW_MODAL);
            }
            stage.setTitle(title);
            line = Ui.label(text, "dim-text");
            line.setMaxWidth(440);
            bar.setMaxWidth(Double.MAX_VALUE);
            box = new VBox(12, line, bar);
            box.setPadding(new Insets(18));
            box.setPrefWidth(480);
            box.getStyleClass().add("progress-box");
            Scene scene = new Scene(box);
            Theme.apply(scene);
            stage.setScene(scene);
            stage.setOnCloseRequest(e -> e.consume());
        }
    }
}
