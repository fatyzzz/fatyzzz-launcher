import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * Interface languages: English, German, French. The language follows the system unless
 * the user picks one; the pick is kept in settings.properties in the launcher's folder.
 * English texts are written at the call site (PatchbayLauncher.t); German and French
 * are looked up here by the English text, and fall back to English when a text is missing.
 */
final class I18n {
    private I18n() { }

    static final List<String> CODES = List.of("en", "de", "fr");
    static final String AUTO = "auto";
    private static String lang;

    static Path settingsFile() { return PatchbayLauncher.data().resolve("settings.properties"); }

    /** The user's pick: auto, en, de or fr. */
    static String choice() {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(settingsFile())) {
            p.load(in);
        } catch (IOException ignored) { }
        String v = p.getProperty("language", AUTO);
        return CODES.contains(v) ? v : AUTO;
    }

    static void choose(String code) throws IOException {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(settingsFile())) {
            p.load(in);
        } catch (IOException ignored) { }
        p.setProperty("language", CODES.contains(code) ? code : AUTO);
        Files.createDirectories(settingsFile().getParent());
        try (OutputStream out = Files.newOutputStream(settingsFile())) {
            p.store(out, "fatyzzz Launcher");
        }
        lang = null;
    }

    /** Any other remembered setting; null when it was never set. */
    static String setting(String key) {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(settingsFile())) {
            p.load(in);
        } catch (IOException ignored) { }
        return p.getProperty(key);
    }

    static void remember(String key, String value) {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(settingsFile())) {
            p.load(in);
        } catch (IOException ignored) { }
        p.setProperty(key, value);
        try {
            Files.createDirectories(settingsFile().getParent());
            try (OutputStream out = Files.newOutputStream(settingsFile())) {
                p.store(out, "fatyzzz Launcher");
            }
        } catch (IOException ignored) { }
    }

    /** The language in use: the pick, else the system language if it is one of ours, else English. */
    static String lang() {
        if (lang == null) {
            String c = choice();
            if (c.equals(AUTO)) {
                String system = Locale.getDefault().getLanguage();
                c = CODES.contains(system) ? system : "en";
            }
            lang = c;
        }
        return lang;
    }

    static String t(String en) {
        return switch (lang()) {
            case "de" -> other(en, 0);
            case "fr" -> other(en, 1);
            default -> en;
        };
    }

    private static String other(String en, int index) {
        String[] found = TEXTS.get(en);
        return found == null ? en : found[index];
    }

    private static final Map<String, String[]> TEXTS = new HashMap<>();
    private static void add(String en, String de, String fr) { TEXTS.put(en, new String[] { de, fr }); }

    static {
        // first tab
        add("Mods", "Mods", "Mods");
        add("Patchbay isn't installed yet.", "Patchbay ist noch nicht installiert.", "Patchbay n'est pas encore installé.");
        add("Patchbay isn't installed.", "Patchbay ist nicht installiert.", "Patchbay n'est pas installé.");
        add("Installed version: ", "Installierte Version: ", "Version installée : ");
        add("Latest version: ", "Neueste Version: ", "Dernière version : ");
        add("You have the latest version.", "Du hast die neueste Version.", "Vous avez la dernière version.");
        add("Install", "Installieren", "Installer");
        add("Installed", "Installiert", "Installée");
        add("Update", "Aktualisieren", "Mettre à jour");
        add("Switch to this version", "Zu dieser Version wechseln", "Passer à cette version");
        add("Checking for updates…", "Suche nach Updates…", "Recherche de mises à jour…");
        add("Couldn't check for updates.", "Updates konnten nicht geprüft werden.", "Impossible de vérifier les mises à jour.");
        add("A new Patchbay version is available: ", "Eine neue Patchbay-Version ist verfügbar: ", "Une nouvelle version de Patchbay est disponible : ");
        add("Install fatyzzz BML %s?", "fatyzzz BML %s installieren?", "Installer fatyzzz BML %s ?");
        add("Faster mod preparation, our fixes.", "Schnellere Vorbereitung der Mods, unsere Korrekturen.", "Préparation des mods plus rapide, nos corrections.");
        add("Not now", "Nicht jetzt", "Pas maintenant");
        add("Quit Bitwig Studio and the Patchbay window, then try again.",
            "Beende Bitwig Studio und das Patchbay-Fenster und versuche es dann erneut.",
            "Quittez Bitwig Studio et la fenêtre Patchbay, puis réessayez.");
        add("Downloading ", "Download ", "Téléchargement de ");
        add("Unpacking…", "Entpacken…", "Décompression…");
        add("Carrying over mods and themes…", "Mods und Themes werden übernommen…", "Reprise des mods et des thèmes…");
        add("Done. Active version: ", "Fertig. Aktive Version: ", "Terminé. Version active : ");
        add("Patchbay is already running.", "Patchbay läuft bereits.", "Patchbay est déjà en cours d'exécution.");
        add("Starting Patchbay…", "Patchbay wird gestartet…", "Lancement de Patchbay…");
        add("System language", "Systemsprache", "Langue du système");
        add("Add to Dock", "Zum Dock hinzufügen", "Ajouter au Dock");
        add("Add fatyzzz Launcher to the Dock, so it's one click away?",
            "fatyzzz Launcher zum Dock hinzufügen, damit er mit einem Klick erreichbar ist?",
            "Ajouter fatyzzz Launcher au Dock pour l'ouvrir en un clic ?");
        add("fatyzzz Launcher is in the Dock now.", "fatyzzz Launcher ist jetzt im Dock.", "fatyzzz Launcher est maintenant dans le Dock.");
        add("Couldn't add it to the Dock. Drag fatyzzz Launcher from Applications onto the Dock instead.",
            "Das Hinzufügen zum Dock hat nicht geklappt. Ziehe fatyzzz Launcher stattdessen aus Programme ins Dock.",
            "Impossible de l'ajouter au Dock. Faites plutôt glisser fatyzzz Launcher depuis Applications vers le Dock.");
        add("Move fatyzzz Launcher to the Applications folder first, then add it to the Dock.",
            "Verschiebe fatyzzz Launcher zuerst in den Ordner Programme und füge ihn dann zum Dock hinzu.",
            "Déplacez d'abord fatyzzz Launcher dans le dossier Applications, puis ajoutez-le au Dock.");
        // errors
        add("No macOS download in the release list.", "In der Release-Liste gibt es keinen Download für macOS.", "Aucun téléchargement pour macOS dans la liste des versions.");
        add("GitHub is rate-limiting requests. Try again in an hour.",
            "GitHub begrenzt gerade die Anfragen. Versuche es in einer Stunde erneut.",
            "GitHub limite temporairement les requêtes. Réessayez dans une heure.");
        add("GitHub allows 60 requests an hour without a token, and they are used up. Add a GitHub token in Settings (5000 an hour), or try again in an hour.",
            "GitHub erlaubt ohne Token 60 Anfragen pro Stunde, und sie sind aufgebraucht. Trage in den Einstellungen ein GitHub-Token ein (5000 pro Stunde) oder versuche es in einer Stunde erneut.",
            "GitHub autorise 60 requêtes par heure sans jeton, et elles sont épuisées. Ajoutez un jeton GitHub dans les Réglages (5000 par heure) ou réessayez dans une heure.");
        add("GitHub refused the token (HTTP 401). Check it in Settings.", "GitHub hat das Token abgelehnt (HTTP 401). Prüfe es in den Einstellungen.", "GitHub a refusé le jeton (HTTP 401). Vérifiez-le dans les Réglages.");
        add("GitHub token (optional)", "GitHub-Token (optional)", "Jeton GitHub (facultatif)");
        add("No token: 60 requests an hour.", "Kein Token: 60 Anfragen pro Stunde.", "Pas de jeton : 60 requêtes par heure.");
        add("Using the token from this field", "Das Token aus diesem Feld wird benutzt", "Le jeton de ce champ est utilisé");
        add("Using the token from GITHUB_TOKEN / GH_TOKEN", "Das Token aus GITHUB_TOKEN / GH_TOKEN wird benutzt", "Le jeton de GITHUB_TOKEN / GH_TOKEN est utilisé");
        add("Using the token from the gh tool", "Das Token des Programms gh wird benutzt", "Le jeton de l'outil gh est utilisé");
        add(": 5000 requests an hour.", ": 5000 Anfragen pro Stunde.", " : 5000 requêtes par heure.");
        add("GitHub token (optional). The lists of releases are read from GitHub's pages, which have no hourly limit; the few questions left for GitHub's API are limited to 60 an hour without a token. A token with no permissions at all is enough (github.com → Settings → Developer settings → Personal access tokens). Kept in the launcher's settings, sent only to api.github.com.",
            "GitHub-Token (optional). Die Release-Listen werden von GitHubs Seiten gelesen, die kein Stundenlimit haben; die wenigen Fragen, die für GitHubs API bleiben, sind ohne Token auf 60 pro Stunde begrenzt. Ein Token ganz ohne Berechtigungen genügt (github.com → Settings → Developer settings → Personal access tokens). Es wird in den Einstellungen des Launchers gespeichert und nur an api.github.com gesendet.",
            "Jeton GitHub (facultatif). Les listes de versions sont lues sur les pages de GitHub, sans limite horaire ; les quelques questions qui restent pour l'API de GitHub sont limitées à 60 par heure sans jeton. Un jeton sans aucune autorisation suffit (github.com → Settings → Developer settings → Personal access tokens). Il est gardé dans les réglages du lanceur et envoyé uniquement à api.github.com.");
        add("Click a column's head to sort; right-click to choose the columns", "Klicke auf einen Spaltenkopf zum Sortieren; Rechtsklick wählt die Spalten", "Cliquez sur un en-tête de colonne pour trier ; clic droit pour choisir les colonnes");
        add("Your Bitwig and the active Patchbay", "Dein Bitwig und das aktive Patchbay", "Votre Bitwig et le Patchbay actif");
        add("Updated", "Aktualisiert", "Mis à jour");
        add("Compatibility", "Kompatibilität", "Compatibilité");
        add("Native", "Nativ", "Natif");
        add("Translated", "Übersetzt", "Traduit");
        add("Not compatible", "Nicht kompatibel", "Incompatible");
        add("Select every mod in this list, or clear the selection (Cmd/Ctrl+A, Esc)", "Alle Mods dieser Liste auswählen oder die Auswahl aufheben (Cmd/Strg+A, Esc)", "Sélectionner tous les mods de cette liste ou effacer la sélection (Cmd/Ctrl+A, Échap)");
        add("Clear", "Aufheben", "Effacer");
        add("Clear the selection (Esc)", "Auswahl aufheben (Esc)", "Effacer la sélection (Échap)");
        add("Download failed: HTTP ", "Download fehlgeschlagen: HTTP ", "Échec du téléchargement : HTTP ");
        add("The download is incomplete.", "Der Download ist unvollständig.", "Le téléchargement est incomplet.");
        add("The archive is damaged (unzip: ", "Das Archiv ist beschädigt (unzip: ", "L'archive est endommagée (unzip : ");
        add("the SHA-256 doesn't match, the file was refused.", "die SHA-256-Prüfsumme stimmt nicht, die Datei wurde abgelehnt.", "la somme SHA-256 ne correspond pas, le fichier a été refusé.");
        // devices tab
        add("Devices", "Geräte", "Périphériques");
        add("Device", "Gerät", "Périphérique");
        add("downloaded", "geladen", "téléchargé");
        add("Show folder", "Ordner zeigen", "Afficher le dossier");
        add("Project page", "Projektseite", "Page du projet");
        add("Loading the device list…", "Geräteliste wird geladen…", "Chargement de la liste des appareils…");
        add("Updating…", "Wird aktualisiert…", "Mise à jour…");
        add("Offline: showing the list from {time}", "Offline: Liste vom {time}", "Hors ligne : liste du {time}");
        add("Download ticked (", "Ausgewählte laden (", "Télécharger la sélection (");
        add("Quit Bitwig Studio, then try again.", "Beende Bitwig Studio und versuche es dann erneut.", "Quittez Bitwig Studio, puis réessayez.");
        add("Downloading: ", "Download: ", "Téléchargement : ");
        add("Done. In My gear switch on \"Framework: Nitro Devices\" and click Start Bitwig.",
            "Fertig. Schalte unter My gear „Framework: Nitro Devices“ ein und klicke auf Bitwig starten.",
            "Terminé. Dans My gear, activez « Framework: Nitro Devices » et cliquez sur Démarrer Bitwig.");
        add("the file differs from the listed version. Click Refresh and try again.",
            "die Datei weicht von der gelisteten Version ab. Klicke auf Neu laden und versuche es erneut.",
            "le fichier diffère de la version listée. Cliquez sur Actualiser et réessayez.");
        add("Patchbay's folder list can't be read: ", "Patchbays Ordnerliste kann nicht gelesen werden: ", "La liste des dossiers de Patchbay est illisible : ");
        add("Source: ", "Quelle: ", "Source : ");
        // launcher 0.8.0: menu, sections and sources
        add("Sources", "Quellen", "Sources");
        add("Active Patchbay", "Aktives Patchbay", "Patchbay actif");
        add("Patchbay version", "Patchbay-Version", "Version de Patchbay");
        add("Language", "Sprache", "Langue");
        add("Show the data folder", "Datenordner zeigen", "Afficher le dossier des données");
        add("New version ", "Neue Version ", "Nouvelle version ");
        add("New fatyzzz Launcher version: ", "Neue fatyzzz-Launcher-Version: ", "Nouvelle version de fatyzzz Launcher : ");
        add("What's new, and updating the launcher", "Neuerungen und Aktualisierung des Launchers", "Nouveautés et mise à jour du lanceur");
        add("What's new in ", "Neu in ", "Nouveautés de la version ");
        add("Version, what's new and system information", "Version, Neuerungen und Systeminformationen", "Version, nouveautés et informations système");
        add("Source list", "Quellenliste", "Liste des sources");
        add("Active", "Aktiv", "Actives");
        add("Checking the sources on GitHub…", "Quellen auf GitHub werden geprüft…", "Vérification des sources sur GitHub…");
        add("Couldn't get the list of sources from GitHub.", "Die Quellenliste von GitHub konnte nicht geladen werden.", "Impossible d'obtenir la liste des sources depuis GitHub.");
        add("No new sources. You have them all.", "Keine neuen Quellen. Du hast alle.", "Aucune nouvelle source. Vous les avez toutes.");
        add("recommended", "empfohlen", "recommandée");
        add("the list ", "die Liste ", "la liste ");
        add(" and repositories with the topic patchbay-mod, patchbay-devices or patchbay-themes", " und Repositorys mit dem Thema patchbay-mod, patchbay-devices oder patchbay-themes", " et les dépôts avec le sujet patchbay-mod, patchbay-devices ou patchbay-themes");
        add("from the list ", "aus der Liste ", "de la liste ");
        add(", not active yet", ", noch nicht aktiv", ", pas encore actives");
        add("Already active", "Bereits aktiv", "Déjà active");
        add("Keep", "Behalten", "Garder");
        add("Guide", "Anleitung", "Guide");
        add("How to use the launcher", "So benutzt du den Launcher", "Comment utiliser le lanceur");
        add("doesn't exist", "existiert nicht", "n'existe pas");
        add("The repository was deleted, made private or renamed. Mods and devices from it still work, but won't get updates. Check the author's account, or remove the source from the list.", "Das Repository wurde gelöscht, privat gemacht oder umbenannt. Mods und Geräte daraus funktionieren weiter, bekommen aber keine Aktualisierungen. Sieh im Konto des Autors nach oder entferne die Quelle aus der Liste.", "Le dépôt a été supprimé, rendu privé ou renommé. Les mods et appareils qui en viennent fonctionnent toujours, mais ne recevront plus de mises à jour. Vérifiez le compte de l'auteur ou retirez la source de la liste.");
        add("Author's page", "Seite des Autors", "Page de l'auteur");
        add("not in sources", "nicht in Quellen", "hors sources");
        add("Not in your sources", "Nicht in deinen Quellen", "Hors de vos sources");
        add("No source you have switched on offers this mod: it was added by hand, or its repository is gone. It still works, but the launcher won't update it.", "Keine eingeschaltete Quelle bietet diesen Mod an: Er wurde von Hand hinzugefügt, oder sein Repository gibt es nicht mehr. Er funktioniert weiter, aber der Launcher aktualisiert ihn nicht.", "Aucune source activée ne propose ce mod : il a été ajouté à la main, ou son dépôt n'existe plus. Il fonctionne toujours, mais le lanceur ne le mettra pas à jour.");
        add("from Patchbay", "aus Patchbay", "de Patchbay");
        add("Part of Patchbay", "Teil von Patchbay", "Fait partie de Patchbay");
        add("This mod came with Patchbay. Other mods, devices or themes need it, so keep it. It is updated with a new Patchbay version.",
            "Dieser Mod kam mit Patchbay. Andere Mods, Geräte oder Themes brauchen ihn, also behalte ihn. Er wird mit einer neuen Patchbay-Version aktualisiert.",
            "Ce mod est venu avec Patchbay. D'autres mods, appareils ou thèmes en ont besoin, gardez-le. Il est mis à jour avec une nouvelle version de Patchbay.");
        add("Careful, part of Patchbay: ", "Achtung, Teil von Patchbay: ", "Attention, fait partie de Patchbay : ");
        add("They came with Patchbay and other mods, devices and themes need them. Without them those may stop working. You can bring them back in Settings → Patchbay (BML) (Restore Patchbay's mods).",
            "Sie kamen mit Patchbay, und andere Mods, Geräte und Themes brauchen sie. Ohne sie funktionieren diese vielleicht nicht mehr. Du kannst sie unter Einstellungen → Patchbay (BML) zurückholen (Patchbay-Mods wiederherstellen).",
            "Ils sont venus avec Patchbay et d'autres mods, appareils et thèmes en ont besoin. Sans eux, ceux-ci peuvent cesser de fonctionner. Vous pouvez les remettre dans Réglages → Patchbay (BML) (Restaurer les mods de Patchbay).");
        add("Restore Patchbay's mods", "Patchbay-Mods wiederherstellen", "Restaurer les mods de Patchbay");
        add("Mods that came with this Patchbay version are missing. The button gets it again and adds only the missing ones; nothing is overwritten.",
            "Mods, die mit dieser Patchbay-Version kamen, fehlen. Die Schaltfläche lädt sie erneut und ergänzt nur die fehlenden; nichts wird überschrieben.",
            "Des mods venus avec cette version de Patchbay manquent. Le bouton la télécharge à nouveau et n'ajoute que ceux qui manquent ; rien n'est écrasé.");
        add("Couldn't find version ", "Version nicht gefunden: ", "Version introuvable : ");
        add(" on GitHub. Check the connection and click Refresh.", " auf GitHub. Prüfe die Verbindung und klicke auf Neu laden.", " sur GitHub. Vérifiez la connexion et cliquez sur Actualiser.");
        add("The archive has no mods folder.", "Das Archiv hat keinen Ordner mods.", "L'archive n'a pas de dossier mods.");
        add("Patchbay's mods restored: ", "Patchbay-Mods wiederhergestellt: ", "Mods de Patchbay restaurés : ");
        add("The new launcher version couldn't be put in place, so this one is still running (", "Die neue Launcher-Version konnte nicht eingesetzt werden, daher läuft weiter diese (", "La nouvelle version du lanceur n'a pas pu être mise en place, celle-ci tourne donc toujours (");
        add("). Get the new version from the release page and replace the launcher's folder with it; settings, Patchbay and mods stay.",
            "). Lade die neue Version von der Release-Seite und ersetze damit den Ordner des Launchers; Einstellungen, Patchbay und Mods bleiben.",
            "). Téléchargez la nouvelle version sur la page de la version et remplacez le dossier du lanceur ; réglages, Patchbay et mods restent.");
        add("Release page", "Release-Seite", "Page de la version");
        add("Details: ", "Details: ", "Détails : ");
        add("a list: ", "eine Liste: ", "une liste : ");
        add(" theme repositories", " Theme-Repositorys", " dépôts de thèmes");
        add("withdrawn", "zurückgezogen", "retiré");
        add("removed", "entfernt", "supprimé");
        add("Removed from repo", "Aus dem Repo entfernt", "Supprimés du dépôt");
        add("Not in sources", "Nicht in Quellen", "Hors sources");
        add("New", "Neu", "Nouveaux");
        add("Removed", "Entfernt", "Supprimés");
        add("Show Patchbay's mods in My gear", "Patchbay-Mods unter My gear anzeigen", "Afficher les mods de Patchbay dans My gear");
        add("frameworks that came with Patchbay; other mods need them", "Frameworks, die mit Patchbay kamen; andere Mods brauchen sie", "frameworks venus avec Patchbay ; d'autres mods en ont besoin");
        add("Clear the GitHub memory", "GitHub-Speicher leeren", "Vider la mémoire GitHub");
        add("Cleared", "Geleert", "Vidée");
        add("The launcher keeps the lists it got from GitHub to save requests. If it shows something its repository no longer has, clear this memory: everything is fetched again. Installed mods, devices and themes stay.",
            "Der Launcher merkt sich die von GitHub geladenen Listen, um Anfragen zu sparen. Zeigt er etwas, das es im Repository nicht mehr gibt, leere diesen Speicher: alles wird neu geladen. Installierte Mods, Geräte und Themes bleiben.",
            "Le lanceur garde les listes reçues de GitHub pour économiser les requêtes. S'il affiche quelque chose que le dépôt n'a plus, videz cette mémoire : tout est téléchargé à nouveau. Les mods, appareils et thèmes installés restent.");
        add("Withdrawn by its author because of problems", "Vom Autor wegen Problemen zurückgezogen", "Retiré par son auteur à cause de problèmes");
        add("Removed from the repository", "Aus dem Repository entfernt", "Supprimé du dépôt");
        add("Best switch it off or uninstall it.", "Am besten ausschalten oder deinstallieren.", "Mieux vaut le désactiver ou le désinstaller.");
        add(" still works, but won't get updates. You can keep it or uninstall it.", " funktioniert weiter, bekommt aber keine Aktualisierungen mehr. Du kannst es behalten oder deinstallieren.", " fonctionne toujours, mais ne recevra plus de mises à jour. Vous pouvez le garder ou le désinstaller.");
        add("This mod", "Dieser Mod", "Ce mod");
        add("This device", "Dieses Gerät", "Cet appareil");
        add("Removed from their repository (still work, no updates): ", "Aus ihrem Repository entfernt (funktionieren weiter, ohne Aktualisierungen): ", "Supprimés de leur dépôt (fonctionnent toujours, sans mises à jour) : ");
        add("The author withdrew because of problems:", "Der Autor hat wegen Problemen zurückgezogen:", "L'auteur a retiré à cause de problèmes :");
        add("Switch off now? The files stay on disk; you can switch them on or uninstall them later.", "Jetzt ausschalten? Die Dateien bleiben auf dem Datenträger; du kannst sie später wieder einschalten oder deinstallieren.", "Désactiver maintenant ? Les fichiers restent sur le disque ; vous pourrez les réactiver ou les désinstaller plus tard.");
        add("Repository", "Repository", "Dépôt");
        add("Click a repository in the list to see who made it and what's in it, and to add it to the active sources.", "Klicke auf ein Repository in der Liste, um zu sehen, wer es gemacht hat und was darin ist, und um es zu den aktiven Quellen hinzuzufügen.", "Cliquez sur un dépôt dans la liste pour voir qui l'a créé et ce qu'il contient, et pour l'ajouter aux sources actives.");
        add("checking…", "wird geprüft…", "vérification…");
        add("couldn't check", "konnte nicht geprüft werden", "vérification impossible");
        add("nothing the launcher can get", "nichts, was der Launcher laden kann", "rien que le lanceur puisse récupérer");
        add("Holds", "Enthält", "Contient");
        add("Last change", "Letzte Änderung", "Dernière modification");
        add("Licence", "Lizenz", "Licence");
        add("Stars", "Sterne", "Étoiles");
        add("Add to active", "Zu den aktiven hinzufügen", "Ajouter aux actives");
        add("Repository page", "Repository-Seite", "Page du dépôt");
        add("Recommended", "Empfohlen", "Recommandées");
        add("Sources view", "Quellenansicht", "Vue des sources");
        add("New: ", "Neu: ", "Nouvelles : ");
        add("New recommended sources: ", "Neue empfohlene Quellen: ", "Nouvelles sources recommandées : ");
        add("a new version is available: ", "eine neue Version ist verfügbar: ", "une nouvelle version est disponible : ");
        add("you have the newest version", "du hast die neueste Version", "vous avez la version la plus récente");
        add("couldn't check for a new version", "neue Version konnte nicht geprüft werden", "impossible de vérifier s'il existe une nouvelle version");
        add("Copy", "Kopieren", "Copier");
        add("Copied", "Kopiert", "Copié");
        add("System information", "Systeminformationen", "Informations système");
        add("Paste this into a problem report. Versions and names only, nothing personal.", "Füge das in eine Problemmeldung ein. Nur Versionen und Namen, nichts Persönliches.", "Collez ceci dans un signalement. Uniquement des versions et des noms, rien de personnel.");
        add("Add", "Hinzufügen", "Ajouter");
        add("Checking the Bitwig version…", "Bitwig-Version wird geprüft…", "Vérification de la version de Bitwig…");
        add(" doesn't support your Bitwig ", " unterstützt dein Bitwig nicht: ", " ne prend pas en charge votre Bitwig ");
        add("Supported Bitwig versions (", "Unterstützte Bitwig-Versionen (", "Versions de Bitwig prises en charge (");
        add("Start anyway", "Trotzdem starten", "Démarrer quand même");
        add("Get a map", "Map besorgen", "Obtenir une map");
        add("Build a map for this Bitwig", "Map für dieses Bitwig erstellen", "Créer une map pour ce Bitwig");
        add("Map", "Map", "Map");
        add("map", "Map", "map");
        add("revision", "Revision", "révision");
        add("no map in this Patchbay", "keine Map in diesem Patchbay", "aucune map dans ce Patchbay");
        add("Getting a map for your Bitwig…", "Map für dein Bitwig wird besorgt…", "Obtention d'une map pour votre Bitwig…");
        add("Building the map: ", "Map wird erstellt: ", "Création de la map : ");
        add("Downloading the map…", "Map wird geladen…", "Téléchargement de la map…");
        add("Downloading the map… ", "Map wird geladen… ", "Téléchargement de la map… ");
        add("Without a map Patchbay won't start (it stops with \"exit code 1\"). The launcher can get a map made by automap: ours if we have one for your Bitwig, else it builds one here from your Bitwig in about half a minute. Every name a mod uses is checked and unsure ones are left out, so such a mod shows as unavailable instead of loading the wrong code.",
            "Ohne Map startet Patchbay nicht (es endet mit „exit code 1“). Der Launcher kann eine mit automap erstellte Map besorgen: unsere, falls es eine für dein Bitwig gibt, sonst erstellt er sie hier aus deinem Bitwig in etwa einer halben Minute. Jeder Name, den ein Mod benutzt, wird geprüft, unsichere werden weggelassen: so ein Mod erscheint dann als nicht verfügbar, statt falschen Code zu laden.",
            "Sans map, Patchbay ne démarre pas (il s'arrête avec « exit code 1 »). Le lanceur peut obtenir une map faite par automap : la nôtre s'il en existe une pour votre Bitwig, sinon il la crée ici à partir de votre Bitwig en une demi-minute environ. Chaque nom utilisé par un mod est vérifié et les noms incertains sont laissés de côté : un tel mod apparaît alors indisponible au lieu de charger le mauvais code.");
        add("Builds a Patchbay map from your Bitwig's own bitwig.jar, checks the mods with it and keeps it in Patchbay's maps folder. Takes about half a minute.",
            "Erstellt eine Patchbay-Map aus dem bitwig.jar deines Bitwig, prüft die Mods damit und legt sie in Patchbays maps-Ordner. Dauert etwa eine halbe Minute.",
            "Crée une map Patchbay à partir du bitwig.jar de votre Bitwig, vérifie les mods avec elle et la range dans le dossier maps de Patchbay. Prend une demi-minute environ.");
        add("Checking the mods with your Bitwig…", "Mods werden mit deinem Bitwig geprüft…", "Vérification des mods avec votre Bitwig…");
        add("Couldn't read Bitwig's bitwig.jar.", "Bitwigs bitwig.jar lässt sich nicht lesen.", "Impossible de lire le bitwig.jar de Bitwig.");
        add("Patchbay has no map for ", "Patchbay hat keine Map für ", "Patchbay n'a pas de map pour ");
        add(" to build from.", ", aus der sich eine erstellen ließe.", " à partir de laquelle en créer une.");
        add("Building the map failed: ", "Erstellen der Map fehlgeschlagen: ", "Échec de la création de la map : ");
        add("Patchbay wouldn't pick the new map for your Bitwig.", "Patchbay würde die neue Map für dein Bitwig nicht wählen.", "Patchbay ne choisirait pas la nouvelle map pour votre Bitwig.");
        add("The automap program is missing from the launcher. Please reinstall the launcher.",
            "Das Programm automap fehlt im Launcher. Bitte installiere den Launcher neu.", "Le programme automap manque dans le lanceur. Réinstallez le lanceur.");
        add("The downloaded map is damaged (SHA-256 differs).", "Die geladene Map ist beschädigt (SHA-256 weicht ab).", "La map téléchargée est endommagée (SHA-256 différent).");
        add("The map was built in {n} s.", "Die Map wurde in {n} s erstellt.", "La map a été créée en {n} s.");
        add("It was built without the code of Bitwig {v} (the launcher keeps a version's bitwig.jar only once you have run it), so fewer mods may work.",
            "Sie wurde ohne den Code von Bitwig {v} erstellt (der Launcher behält das bitwig.jar einer Version erst, wenn du sie ausgeführt hast), daher funktionieren eventuell weniger Mods.",
            "Elle a été créée sans le code de Bitwig {v} (le lanceur ne garde le bitwig.jar d'une version qu'une fois que vous l'avez lancée), donc moins de mods pourraient fonctionner.");
        add("These mods can't load with your Bitwig:", "Diese Mods können mit deinem Bitwig nicht laden:", "Ces mods ne peuvent pas se charger avec votre Bitwig :");
        add("These mods can't load with your Bitwig {v}:", "Diese Mods können mit deinem Bitwig {v} nicht laden:", "Ces mods ne peuvent pas se charger avec votre Bitwig {v} :");
        add("Starts Bitwig with the mods switched on, without Patchbay's window.", "Startet Bitwig mit den eingeschalteten Mods, ohne Patchbays Fenster.",
            "Démarre Bitwig avec les mods activés, sans la fenêtre de Patchbay.");
        add("Cancel", "Abbrechen", "Annuler");
        // switching off and uninstalling mods and devices
        add("on", "an", "activé");
        add("off", "aus", "désactivé");
        add("Switch off", "Ausschalten", "Désactiver");
        add("Switch on", "Einschalten", "Activer");
        add("Uninstall", "Deinstallieren", "Désinstaller");
        add("mod.json can't be read", "mod.json lässt sich nicht lesen", "mod.json est illisible");
        add("mod.json has no mod section", "mod.json hat keinen Abschnitt mod", "mod.json n'a pas de section mod");
        add("mod.json has no mod.id", "mod.json hat keine mod.id", "mod.json n'a pas de mod.id");
        add("the folder doesn't match the mod ID", "der Ordner passt nicht zur Mod-ID", "le dossier ne correspond pas à l'ID du mod");
        add("mod.json has no version", "mod.json hat keine Version", "mod.json n'a pas de version");
        add("a built mod without its targets", "ein gebauter Mod ohne targets", "un mod compilé sans ses targets");
        add("Install failed: ", "Installation fehlgeschlagen: ", "Échec de l'installation : ");
        add("Invalid manifest: ", "Ungültiges Manifest: ", "Manifeste invalide : ");
        add("Missing required mod: ", "Benötigter Mod fehlt: ", "Mod requis manquant : ");
        add("Withdrawn by its author", "Vom Autor zurückgezogen", "Retiré par son auteur");
        add("Switched on", "Eingeschaltet", "Activé");
        add("Switched off", "Ausgeschaltet", "Désactivé");
        add("switched off", "ausgeschaltet", "désactivé");
        add("1 mod needs attention", "1 Mod braucht Aufmerksamkeit", "1 mod demande votre attention");
        add("{n} mods need attention", "{n} Mods brauchen Aufmerksamkeit", "{n} mods demandent votre attention");
        add("Not installed", "Nicht installiert", "Non installés");
        add("Switch this mod on or off", "Diesen Mod ein- oder ausschalten", "Activer ou désactiver ce mod");
        add("failed install", "fehlgeschlagene Installation", "installation échouée");
        add("invalid manifest", "ungültiges Manifest", "manifeste invalide");
        add("incompatible with your Bitwig", "nicht kompatibel mit deinem Bitwig", "incompatible avec votre Bitwig");
        add("missing required mod", "benötigter Mod fehlt", "mod requis manquant");
        add("withdrawn by the author", "vom Autor zurückgezogen", "retiré par l'auteur");
        add("Problems", "Probleme", "Problèmes");
        add("{n} selected", "{n} ausgewählt", "{n} sélectionnés");
        add("1 change", "1 Änderung", "1 modification");
        add("{n} changes", "{n} Änderungen", "{n} modifications");
        add("Restart Bitwig", "Bitwig neu starten", "Redémarrer Bitwig");
        add("Switched-on mods that need them and will stop working: ", "Eingeschaltete Mods, die sie brauchen und nicht mehr funktionieren: ", "Mods activés qui en ont besoin et cesseront de fonctionner : ");
        add(" mods: ", " Mods: ", " mods : ");
        add(" devices: ", " Geräte: ", " appareils : ");
        add(" themes: ", " Themes: ", " thèmes : ");
        add("Category", "Kategorie", "Catégorie");
        add("Popular", "Beliebt", "Populaires");
        add("Recently updated", "Zuletzt aktualisiert", "Mis à jour récemment");
        add("Name A–Z", "Name A–Z", "Nom A–Z");
        add("Categories", "Kategorien", "Catégories");
        add("Favourites", "Favoriten", "Favoris");
        add("Add to favourites", "Zu Favoriten hinzufügen", "Ajouter aux favoris");
        add("Remove from favourites", "Aus Favoriten entfernen", "Retirer des favoris");
        add("The files are deleted from Patchbay. To bring a theme back, install it again.", "Die Dateien werden aus Patchbay gelöscht. Um ein Theme zurückzuholen, installiere es erneut.", "Les fichiers sont supprimés de Patchbay. Pour récupérer un thème, réinstallez-le.");
        add("Switch off ", "Ausschalten: ", "Désactiver ");
        add("Switched on: ", "Eingeschaltet: ", "Activé : ");
        add("Switched off: ", "Ausgeschaltet: ", "Désactivé : ");
        add("Uninstall ", "Deinstallieren: ", "Désinstaller ");
        add("Uninstalled: ", "Deinstalliert: ", "Désinstallé : ");
        add("The files are deleted from disk. To bring a mod back, install it again. To only stop loading it, choose Switch off.",
            "Die Dateien werden von der Festplatte gelöscht. Um einen Mod zurückzuholen, installiere ihn erneut. Um ihn nur nicht mehr zu laden, wähle Ausschalten.",
            "Les fichiers sont supprimés du disque. Pour récupérer un mod, réinstallez-le. Pour seulement ne plus le charger, choisissez Désactiver.");
        add("The files are deleted from disk. To bring a device back, download it again. To only hide it, choose Switch off.",
            "Die Dateien werden von der Festplatte gelöscht. Um ein Gerät zurückzuholen, lade es erneut herunter. Um es nur auszublenden, wähle Ausschalten.",
            "Les fichiers sont supprimés du disque. Pour récupérer un appareil, téléchargez-le à nouveau. Pour seulement le masquer, choisissez Désactiver.");
        add("The changes are described on the release page.", "Die Änderungen stehen auf der Release-Seite.", "Les changements sont décrits sur la page de la version.");
        add("The launcher closes for a moment and starts again. Patchbay, mods and settings stay as they are.", "Der Launcher schließt sich kurz und startet neu. Patchbay, Mods und Einstellungen bleiben unverändert.", "Le lanceur se ferme un instant et redémarre. Patchbay, les mods et les réglages restent tels quels.");
        add("This copy can't update itself: get the new version from the release page.", "Diese Kopie kann sich nicht selbst aktualisieren: Lade die neue Version von der Release-Seite.", "Cette copie ne peut pas se mettre à jour seule : téléchargez la nouvelle version depuis la page de la version.");
        add("Report a problem", "Problem melden", "Signaler un problème");
        add("All", "Alle", "Tous");
        add("Compatible", "Kompatibel", "Compatibles");
        add("Updates", "Updates", "Mises à jour");
        add("Incompatible", "Inkompatibel", "Incompatibles");
        add("incompatible", "inkompatibel", "incompatible");
        add("Compatible with your Bitwig", "Kompatibel mit deinem Bitwig", "Compatible avec votre Bitwig");
        add("Not compatible with your Bitwig", "Nicht kompatibel mit deinem Bitwig", "Incompatible avec votre Bitwig");
        add("Your Bitwig:", "Dein Bitwig:", "Votre Bitwig :");
        add("Your Bitwig", "Dein Bitwig", "Votre Bitwig");
        add("Show", "Anzeigen", "Afficher");
        add("don't know", "weiß nicht", "je ne sais pas");
        add("Built for exactly your Bitwig.", "Genau für dein Bitwig gebaut.", "Compilé exactement pour votre Bitwig.");
        add("Install anyway", "Trotzdem installieren", "Installer quand même");
        add("This mod won't run on your Bitwig, and Patchbay will show it as not available. Install it anyway?", "Dieser Mod läuft auf deinem Bitwig nicht, und Patchbay zeigt ihn als nicht verfügbar. Trotzdem installieren?", "Ce mod ne fonctionnera pas sur votre Bitwig, et Patchbay l'affichera comme indisponible. L'installer quand même ?");
        add("No map for Bitwig {mine} yet.", "Noch keine Map für Bitwig {mine}.", "Pas encore de map pour Bitwig {mine}.");
        add("No map for Bitwig {mine} yet: getting one…", "Noch keine Map für Bitwig {mine}: wird besorgt…", "Pas encore de map pour Bitwig {mine} : obtention en cours…");
        add("No map for your Bitwig yet", "Noch keine Map für dein Bitwig", "Pas encore de map pour votre Bitwig");
        add("Getting one failed:", "Das Besorgen ist fehlgeschlagen:", "L'obtention a échoué :");
        add("Checking the mods took over {n} minutes and was stopped.", "Die Prüfung der Mods dauerte über {n} Minuten und wurde abgebrochen.", "La vérification des mods a pris plus de {n} minutes et a été arrêtée.");
        add("Bitwig Studio.exe wasn't found.", "Bitwig Studio.exe wurde nicht gefunden.", "Bitwig Studio.exe est introuvable.");
        add("Bitwig Studio wasn't found.", "Bitwig Studio wurde nicht gefunden.", "Bitwig Studio est introuvable.");
        add("Bitwig Studio wasn't found. Select Bitwig Studio to use with the mods.", "Bitwig Studio wurde nicht gefunden. Wähle das Bitwig Studio, das mit den Mods laufen soll.",
            "Bitwig Studio est introuvable. Sélectionnez le Bitwig Studio à utiliser avec les mods.");
        add("Select Bitwig Studio…", "Bitwig Studio wählen…", "Sélectionner Bitwig Studio…");
        add("Select Bitwig Studio", "Bitwig Studio wählen", "Sélectionner Bitwig Studio");
        add("Change Bitwig location…", "Bitwig-Speicherort ändern…", "Changer l'emplacement de Bitwig…");
        add("Change Bitwig…", "Bitwig ändern…", "Changer de Bitwig…");
        add("That isn't Bitwig Studio: its bitwig.jar wasn't found there.", "Das ist kein Bitwig Studio: Dort wurde keine bitwig.jar gefunden.",
            "Ce n'est pas Bitwig Studio : son bitwig.jar est introuvable à cet endroit.");
        add("Copy details", "Details kopieren", "Copier les détails");
        add("No permission to write:", "Keine Schreibberechtigung:", "Pas le droit d'écrire :");
        add("The launcher can't build maps on this computer (its automap program is for x86-64 Linux), and no published map for your Bitwig could be downloaded.", "Der Launcher kann auf diesem Computer keine Maps bauen (sein automap-Programm ist für x86-64-Linux), und eine veröffentlichte Map für dein Bitwig ließ sich nicht laden.", "Le lanceur ne peut pas construire de map sur cet ordinateur (son programme automap est pour Linux x86-64), et aucune map publiée pour votre Bitwig n'a pu être téléchargée.");
        add("Getting a map for Bitwig {v}…", "Map für Bitwig {v} wird besorgt…", "Obtention d'une map pour Bitwig {v}…");
        add("Couldn't get a map for your Bitwig:", "Konnte keine Map für dein Bitwig besorgen:", "Impossible d'obtenir une map pour votre Bitwig :");
        add("The mod is built for Bitwig {built}. Patchbay's map for your Bitwig ({mine}) doesn't know that build, so it can't run.", "Der Mod ist für Bitwig {built} gebaut. Die Patchbay-Map für dein Bitwig ({mine}) kennt diesen Build nicht, daher kann er nicht laufen.", "Le mod est compilé pour Bitwig {built}. La map Patchbay de votre Bitwig ({mine}) ne connaît pas cette version, il ne peut donc pas fonctionner.");
        add("Built for Bitwig {built}. Patchbay translates it to your Bitwig {mine}.", "Gebaut für Bitwig {built}. Patchbay übersetzt ihn für dein Bitwig {mine}.", "Compilé pour Bitwig {built}. Patchbay le traduit pour votre Bitwig {mine}.");
        add("The mod is built for Bitwig {built}, and Patchbay's map for your Bitwig ({mine}) has no translation from that build.", "Der Mod ist für Bitwig {built} gebaut, und die Patchbay-Map für dein Bitwig ({mine}) hat keine Übersetzung von diesem Build.", "Le mod est compilé pour Bitwig {built}, et la map Patchbay de votre Bitwig ({mine}) n'a pas de traduction depuis cette version.");
        add("Add to the applications menu", "Zum Anwendungsmenü hinzufügen", "Ajouter au menu des applications");
        add("Add fatyzzz Launcher to the applications menu?", "fatyzzz Launcher zum Anwendungsmenü hinzufügen?", "Ajouter fatyzzz Launcher au menu des applications ?");
        add("fatyzzz Launcher is in the applications menu now.", "fatyzzz Launcher ist jetzt im Anwendungsmenü.", "fatyzzz Launcher est maintenant dans le menu des applications.");
        add("Couldn't add it to the applications menu.", "Konnte nicht zum Anwendungsmenü hinzugefügt werden.", "Impossible de l'ajouter au menu des applications.");
        add("fatyzzz Launcher is fatyzzz's fork of Patchbay Launcher, an unofficial project by Marius R. It is not part of Patchbay: report problems on its GitHub page (fatyzzz/fatyzzz-launcher), not to the authors of Patchbay.",
            "fatyzzz Launcher ist fatyzzz' Fork von Patchbay Launcher, einem inoffiziellen Projekt von Marius R. Er ist kein Teil von Patchbay: Probleme bitte auf seiner GitHub-Seite melden (fatyzzz/fatyzzz-launcher), nicht bei den Autoren von Patchbay.",
            "fatyzzz Launcher est le fork par fatyzzz de Patchbay Launcher, un projet non officiel de Marius R. Il ne fait pas partie de Patchbay : signalez les problèmes sur sa page GitHub (fatyzzz/fatyzzz-launcher), pas aux auteurs de Patchbay.");
        add("About fatyzzz Launcher ", "Über fatyzzz Launcher ", "À propos de fatyzzz Launcher ");
        add("Click a mod in the list to see what it does and needs.", "Klicke auf einen Mod in der Liste, um zu sehen, was er macht und braucht.", "Cliquez sur un mod de la liste pour voir ce qu'il fait et ce qu'il nécessite.");
        add("All authors", "Alle Autoren", "Tous les auteurs");
        add("Working…", "Läuft…", "En cours…");
        add("Show only the switched-on ones.", "Nur die eingeschalteten zeigen.", "N'afficher que ceux qui sont activés.");
        add("Show only the switched-off ones.", "Nur die ausgeschalteten zeigen.", "N'afficher que ceux qui sont désactivés.");
        add("Shows only the switched-on ones. Click to take this filter off.", "Zeigt nur die eingeschalteten. Klicken, um diesen Filter aufzuheben.", "N'affiche que ceux qui sont activés. Cliquez pour retirer ce filtre.");
        add("Shows only the switched-off ones. Click to take this filter off.", "Zeigt nur die ausgeschalteten. Klicken, um diesen Filter aufzuheben.", "N'affiche que ceux qui sont désactivés. Cliquez pour retirer ce filtre.");
        add(" of ", " von ", " sur ");
        add("GitHub can't be reached: the launcher shows the lists it kept.", "GitHub ist nicht erreichbar: Der Launcher zeigt die gemerkten Listen.", "GitHub est injoignable : le lanceur montre les listes gardées.");
        add("Author", "Autor", "Auteur");
        add("Built for", "Gebaut für", "Compilé pour");
        add("Needs", "Benötigt", "Nécessite");
        add("will be added", "wird mitgeladen", "sera ajouté");
        add("missing", "fehlt", "manquant");
        add("too old", "zu alt", "trop ancien");
        add("Install Patchbay in Settings → Patchbay (BML) first.", "Installiere zuerst Patchbay unter Einstellungen → Patchbay (BML).", "Installez d'abord Patchbay dans Réglages → Patchbay (BML).");
        add("Build", "Dateiversion", "Version des fichiers");
        add("Click a device in the list to see its panel and description.", "Klicke auf ein Gerät in der Liste, um sein Panel und seine Beschreibung zu sehen.", "Cliquez sur un appareil de la liste pour voir son panneau et sa description.");
        add("Panel preview: ", "Panel-Vorschau: ", "Aperçu du panneau : ");
        add("Size", "Größe", "Taille");
        add("all", "alle", "toutes");
        add("Files in the repository", "Dateien im Repository", "Fichiers du dépôt");
        add("Releases", "Releases", "Versions publiées");
        add("Added by you · ", "Von dir hinzugefügt · ", "Ajouté par vous · ");
        add("The repository exists, but its releases have no files matching the pattern.", "Das Repository existiert, aber seine Releases enthalten keine Dateien, die zum Muster passen.", "Le dépôt existe, mais ses versions publiées ne contiennent aucun fichier correspondant au motif.");
        add("Patchbay versions found: ", "Gefundene Patchbay-Versionen: ", "Versions de Patchbay trouvées : ");
        add(". Latest: ", ". Neueste: ", ". Dernière : ");
        add("The repository exists, but its releases have no mod ZIPs (name-version.zip).", "Das Repository existiert, aber seine Releases enthalten keine Mod-ZIPs (name-version.zip).", "Le dépôt existe, mais ses versions publiées ne contiennent aucun ZIP de mod (nom-version.zip).");
        add("Mods found: ", "Gefundene Mods: ", "Mods trouvés : ");
        add("The repository exists, but it holds no .bwdevice, .bwmodulator or .bwmodule files.", "Das Repository existiert, enthält aber keine .bwdevice-, .bwmodulator- oder .bwmodule-Dateien.", "Le dépôt existe, mais il ne contient aucun fichier .bwdevice, .bwmodulator ou .bwmodule.");
        add("Device files found: ", "Gefundene Gerätedateien: ", "Fichiers d'appareils trouvés : ");
        add("There is no such repository, or it is private.", "Dieses Repository gibt es nicht, oder es ist privat.", "Ce dépôt n'existe pas ou il est privé.");
        add("Add source", "Quelle hinzufügen", "Ajouter une source");
        add("GitHub repositories the launcher gets Patchbay, mods, devices and themes from.", "GitHub-Repositorys, aus denen der Launcher Patchbay, Mods, Geräte und Themes lädt.", "Dépôts GitHub d'où le lanceur récupère Patchbay, les mods, les appareils et les thèmes.");
        add("one active source", "eine aktive Quelle", "une seule source active");
        add("mod ZIPs from releases", "Mod-ZIPs aus Releases", "ZIP de mods des versions publiées");
        add(".bwdevice, .bwmodulator and .bwmodule files", ".bwdevice-, .bwmodulator- und .bwmodule-Dateien", "fichiers .bwdevice, .bwmodulator et .bwmodule");
        add("+ Add", "+ Hinzufügen", "+ Ajouter");
        add("Add source: ", "Quelle hinzufügen: ", "Ajouter une source : ");
        add("Turn off ", "Ausschalten: ", "Désactiver ");
        add("Turn on ", "Einschalten: ", "Activer ");
        add("built-in", "eingebaut", "intégrée");
        add("Edit", "Bearbeiten", "Modifier");
        add("Edit ", "Bearbeiten: ", "Modifier ");
        add("Patchbay needs one source switched on.", "Patchbay braucht eine eingeschaltete Quelle.", "Patchbay a besoin d'une source activée.");
        add("New source: ", "Neue Quelle: ", "Nouvelle source : ");
        add("Edit source", "Quelle bearbeiten", "Modifier la source");
        add("Group", "Gruppe", "Groupe");
        add("GitHub repository (owner/name)", "GitHub-Repository (Besitzer/Name)", "Dépôt GitHub (propriétaire/nom)");
        add("GitHub repository", "GitHub-Repository", "Dépôt GitHub");
        add("Where files come from", "Woher die Dateien kommen", "Provenance des fichiers");
        add("Releases (ZIP files)", "Releases (ZIP-Dateien)", "Versions publiées (fichiers ZIP)");
        add("Release file (* = version)", "Release-Datei (* = Version)", "Fichier de version (* = version)");
        add("Which release files", "Welche Release-Dateien", "Quels fichiers de version");
        add("Folder in the repository (empty = all)", "Ordner im Repository (leer = alle)", "Dossier du dépôt (vide = tous)");
        add("Patchbay comes from one source at a time. Switching this one on switches the others off.", "Patchbay kommt immer aus einer Quelle. Wenn du diese einschaltest, werden die anderen ausgeschaltet.", "Patchbay provient d'une seule source à la fois. Activer celle-ci désactive les autres.");
        add("Check", "Prüfen", "Vérifier");
        add("Save", "Speichern", "Enregistrer");
        add("Remove source", "Quelle entfernen", "Supprimer la source");
        add("Type the repository as owner/name, for example polarity/bitwig-mods.", "Gib das Repository als Besitzer/Name ein, zum Beispiel polarity/bitwig-mods.", "Saisissez le dépôt sous la forme propriétaire/nom, par exemple polarity/bitwig-mods.");
        add("Checking…", "Wird geprüft…", "Vérification…");
        add("Mods and devices are code that runs inside Bitwig, and themes change how it looks. Only add repositories you trust.\n\nAdd ",
            "Mods und Geräte sind Code, der in Bitwig läuft, und Themes ändern sein Aussehen. Füge nur Repositorys hinzu, denen du vertraust.\n\nHinzufügen: ",
            "Les mods et les appareils sont du code exécuté dans Bitwig, et les thèmes changent son apparence. N'ajoutez que des dépôts de confiance.\n\nAjouter ");
        add("Added.", "Hinzugefügt.", "Ajoutée.");
        add("Saved.", "Gespeichert.", "Enregistrée.");
        add("Removed ", "Entfernt: ", "Supprimée : ");
        add("Open the list", "Liste öffnen", "Ouvrir la liste");
        // launcher 0.9.0: Windows
        add("No Patchbay for this system in the archive (", "Im Archiv ist kein Patchbay für dieses System (", "Pas de Patchbay pour ce système dans l'archive (");
        add(" missing).", " fehlt).", " manquant).");
        add("Bitwig Studio's Java wasn't found.", "Die Java von Bitwig Studio wurde nicht gefunden.", "Le Java de Bitwig Studio est introuvable.");
        add("Add to the Start menu", "Zum Startmenü hinzufügen", "Ajouter au menu Démarrer");
        add("Add fatyzzz Launcher to the Start menu and the desktop?", "fatyzzz Launcher zum Startmenü und zum Desktop hinzufügen?", "Ajouter fatyzzz Launcher au menu Démarrer et au bureau ?");
        add("The shortcut is in the Start menu and on the desktop.", "Die Verknüpfung ist im Startmenü und auf dem Desktop.", "Le raccourci est dans le menu Démarrer et sur le bureau.");
        add("Couldn't create the shortcut. Right-click fatyzzz Launcher.exe and choose \"Pin to Start\".", "Die Verknüpfung konnte nicht erstellt werden. Klicke mit der rechten Maustaste auf fatyzzz Launcher.exe und wähle „An Start anheften“.", "Impossible de créer le raccourci. Faites un clic droit sur fatyzzz Launcher.exe et choisissez « Épingler à l'écran de démarrage ».");
        // mods tab
        add("Available", "Verfügbar", "Disponible");
        add("Source", "Quelle", "Source");
        add("Status", "Status", "État");
        add("update", "Update", "mise à jour");
        add("installed", "installiert", "installé");
        add("new", "neu", "nouveau");
        add("Kind", "Art", "Type");
        add("Refresh", "Neu laden", "Actualiser");
        add("Loading the mod list…", "Mod-Liste wird geladen…", "Chargement de la liste des mods…");
        add("Update all (", "Alle aktualisieren (", "Tout mettre à jour (");
        add("Mod updates: ", "Mod-Updates: ", "Mises à jour de mods : ");
        add("Tick all", "Alle auswählen", "Tout cocher");
        add("Untick all", "Auswahl aufheben", "Tout décocher");
        add("Install ticked (", "Ausgewählte installieren (", "Installer la sélection (");
        add("Installing: ", "Installation: ", "Installation : ");
        add("Done. Switch on new mods in their rows.", "Fertig. Schalte neue Mods in ihrer Zeile ein.", "Terminé. Activez les nouveaux mods dans leur ligne.");
        add("Switch on new mods in their rows.", "Schalte neue Mods in ihrer Zeile ein.", "Activez les nouveaux mods dans leur ligne.");

        // Themes
        add("Themes", "Themes", "Thèmes");
        add("Theme", "Theme", "Thème");
        add("active", "aktiv", "actif");
        add("Loading the theme list…", "Theme-Liste wird geladen…", "Chargement de la liste des thèmes…");
        add("Install Patchbay first.", "Installiere zuerst Patchbay.", "Installez d'abord Patchbay.");
        add("A theme changes Bitwig's colours. Click a theme in the list to see a preview.",
            "Ein Theme ändert die Farben von Bitwig. Klicke auf ein Theme in der Liste, um eine Vorschau zu sehen.",
            "Un thème change les couleurs de Bitwig. Cliquez sur un thème de la liste pour voir un aperçu.");
        add("Theme preview: ", "Theme-Vorschau: ", "Aperçu du thème : ");
        add("active in Patchbay", "in Patchbay aktiv", "actif dans Patchbay");
        add("not installed", "nicht installiert", "non installé");
        add("a newer version is out", "eine neuere Version ist da", "une version plus récente existe");
        add("After changing the theme, click Restart Bitwig.",
            "Klicke nach dem Theme-Wechsel auf Bitwig neu starten.",
            "Après un changement de thème, cliquez sur Redémarrer Bitwig.");
        add("Use this theme", "Dieses Theme verwenden", "Utiliser ce thème");
        add("Turn themes off", "Themes ausschalten", "Désactiver les thèmes");
        add("Close the Patchbay window, then try again.", "Schließe das Patchbay-Fenster und versuche es erneut.", "Fermez la fenêtre Patchbay, puis réessayez.");
        add("Theme set: \"", "Theme gesetzt: „", "Thème choisi : « ");
        add("\". It shows at the next start of Bitwig.", "“. Es erscheint beim nächsten Start von Bitwig.", " ». Il apparaît au prochain lancement de Bitwig.");
        add("Themes are off. Bitwig gets its own colours back at the next start.",
            "Themes sind aus. Bitwig bekommt beim nächsten Start seine eigenen Farben zurück.",
            "Les thèmes sont désactivés. Bitwig retrouve ses couleurs au prochain démarrage.");
        add("Installed. Click \"Use this theme\" to turn it on.",
            "Installiert. Klicke auf „Dieses Theme verwenden“, um es einzuschalten.",
            "Installé. Cliquez sur « Utiliser ce thème » pour l'activer.");
        add("Installed. Pick a theme and click \"Use this theme\".",
            "Installiert. Wähle ein Theme und klicke auf „Dieses Theme verwenden“.",
            "Installé. Choisissez un thème et cliquez sur « Utiliser ce thème ».");
        add("The repository exists, but it holds no themes (.bte files).", "Das Repository existiert, enthält aber keine Themes (.bte-Dateien).", "Le dépôt existe, mais ne contient aucun thème (fichiers .bte).");
        add("Themes found: ", "Gefundene Themes: ", "Thèmes trouvés : ");
        add(".bte themes", ".bte-Themes", "thèmes .bte");

        // New look
        add("Update available", "Update verfügbar", "Mise à jour disponible");
        add("Updates available", "Updates verfügbar", "Mises à jour disponibles");
        add("Updates: ", "Updates: ", "Mises à jour : ");
        add("Sections", "Bereiche", "Sections");
        add("Version", "Version", "Version");
        add("The launcher's channel on the Bitwig Discord", "Kanal des Launchers auf dem Bitwig-Discord", "Le canal du lanceur sur le Discord de Bitwig");
        add("Light appearance", "Helles Erscheinungsbild", "Apparence claire");
        add("Dark appearance", "Dunkles Erscheinungsbild", "Apparence sombre");
        add("Couldn't read the source ", "Quelle konnte nicht gelesen werden: ", "Impossible de lire la source ");
        add("Couldn't read these sources: ", "Diese Quellen konnten nicht gelesen werden: ", "Impossible de lire ces sources : ");
        add("Divider between the list and the details", "Trennlinie zwischen Liste und Details", "Séparateur entre la liste et les détails");
        add("local file", "lokale Datei", "fichier local");
        add("Add a file…", "Datei hinzufügen…", "Ajouter un fichier…");
        add("Add a theme from a .bte file on this computer (themes for Bitwig 6 only)", "Theme aus einer .bte-Datei auf diesem Computer hinzufügen (nur Themes für Bitwig 6)", "Ajouter un thème depuis un fichier .bte de cet ordinateur (thèmes pour Bitwig 6 uniquement)");
        add("Choose a theme file (.bte)", "Theme-Datei wählen (.bte)", "Choisir un fichier de thème (.bte)");
        add("A theme must be a .bte file.", "Ein Theme muss eine .bte-Datei sein.", "Un thème doit être un fichier .bte.");
        add("This isn't a theme: the file holds no colours in the .bte format.", "Das ist kein Theme: Die Datei enthält keine Farben im .bte-Format.", "Ce n'est pas un thème : le fichier ne contient aucune couleur au format .bte.");
        add("This theme is for an older Bitwig: it lacks Bitwig 6's main colours, so it would change very little. It wasn't added.", "Dieses Theme ist für ein älteres Bitwig: Ihm fehlen die Hauptfarben von Bitwig 6, es würde also kaum etwas ändern. Es wurde nicht hinzugefügt.", "Ce thème est destiné à un ancien Bitwig : il lui manque les couleurs principales de Bitwig 6, il changerait donc très peu de choses. Il n'a pas été ajouté.");
        add("A theme with this name is already in Patchbay. Replace it?", "Ein Theme mit diesem Namen ist bereits in Patchbay. Ersetzen?", "Un thème portant ce nom est déjà dans Patchbay. Le remplacer ?");
        add("Added. Click \"Use this theme\" to turn it on.", "Hinzugefügt. Klicke auf „Dieses Theme verwenden“, um es einzuschalten.", "Ajouté. Cliquez sur « Utiliser ce thème » pour l'activer.");
        add("Newest", "Neueste", "Plus récents");
        add("Sort", "Sortieren", "Trier");
        add("Sort by", "Sortieren nach", "Trier par");
        add("Date added", "Hinzugefügt", "Date d'ajout");
        add("Any status", "Jeder Status", "Tous les états");
        add("Works on my Bitwig", "Läuft auf meinem Bitwig", "Compatible avec mon Bitwig");
        add("Remove filter", "Filter entfernen", "Retirer le filtre");
        add("Clear all", "Alle entfernen", "Tout effacer");
        add("1 mod", "1 Mod", "1 mod");
        add("{n} mods", "{n} Mods", "{n} mods");
        add("1 device", "1 Gerät", "1 appareil");
        add("{n} devices", "{n} Geräte", "{n} appareils");
        add("1 theme", "1 Theme", "1 thème");
        add("{n} themes", "{n} Themes", "{n} thèmes");
        add("Released", "Veröffentlicht", "Publié");
        add("Name", "Name", "Nom");
        add("Search", "Suchen", "Rechercher");
        add("Settings", "Einstellungen", "Réglages");
        add("The launcher's data folder: the installed Patchbay versions, settings and logs.", "Der Datenordner des Launchers: die installierten Patchbay-Versionen, Einstellungen und Protokolle.", "Le dossier de données du lanceur : les versions de Patchbay installées, les réglages et les journaux.");
        add("Close", "Schließen", "Fermer");
        add("fatyzzz Launcher couldn't start.", "fatyzzz Launcher konnte nicht gestartet werden.", "fatyzzz Launcher n'a pas pu démarrer.");
        add("Copy the details", "Details kopieren", "Copier les détails");
        add("Show the log folder", "Log-Ordner anzeigen", "Afficher le dossier des journaux");
        add("The details are in the file: ", "Die Details stehen in der Datei: ", "Les détails sont dans le fichier : ");
        add("Save a backup…", "Sicherung speichern…", "Enregistrer une sauvegarde…");
        add("Restore from a backup…", "Aus Sicherung wiederherstellen…", "Restaurer une sauvegarde…");
        add("A backup of your settings: the mods switched on, the chosen theme with the theme files, and the sources in one file, for example to move to another computer.", "Eine Sicherung deiner Einstellungen: eingeschaltete Mods, das gewählte Theme mit den Theme-Dateien und die Quellen in einer Datei, zum Beispiel für den Umzug auf einen anderen Computer.", "Une sauvegarde de vos réglages : les mods activés, le thème choisi avec ses fichiers et les sources dans un seul fichier, par exemple pour passer sur un autre ordinateur.");
        add("Save the settings backup", "Einstellungs-Sicherung speichern", "Enregistrer la sauvegarde des réglages");
        add("There is nothing to save yet: Patchbay hasn't been started and there are no sources of your own.", "Es gibt noch nichts zu sichern: Patchbay wurde noch nicht gestartet und es gibt keine eigenen Quellen.", "Il n'y a encore rien à enregistrer : Patchbay n'a pas été lancé et il n'y a pas de sources personnelles.");
        add("Backup saved: ", "Sicherung gespeichert: ", "Sauvegarde enregistrée : ");
        add("Couldn't save the backup: ", "Sicherung konnte nicht gespeichert werden: ", "Impossible d'enregistrer la sauvegarde : ");
        add("Close Patchbay and Bitwig, then restore the backup.", "Schließe Patchbay und Bitwig und stelle dann die Sicherung wieder her.", "Fermez Patchbay et Bitwig, puis restaurez la sauvegarde.");
        add("Choose a settings backup", "Einstellungs-Sicherung wählen", "Choisir une sauvegarde des réglages");
        add("Restoring replaces the current list of mods switched on, the chosen theme and the sources. Continue?", "Die Wiederherstellung ersetzt die aktuelle Liste der eingeschalteten Mods, das gewählte Theme und die Quellen. Fortfahren?", "La restauration remplace la liste actuelle des mods activés, le thème choisi et les sources. Continuer ?");
        add("Couldn't restore the backup: ", "Sicherung konnte nicht wiederhergestellt werden: ", "Impossible de restaurer la sauvegarde : ");
        add("This isn't a fatyzzz Launcher settings backup.", "Das ist keine Einstellungs-Sicherung von fatyzzz Launcher.", "Ce n'est pas une sauvegarde des réglages de fatyzzz Launcher.");
        add("Cut", "Ausschneiden", "Couper");
        add("Paste", "Einfügen", "Coller");
        add("Select all", "Alles auswählen", "Tout sélectionner");
        add("Clear selection ({n})", "Auswahl aufheben ({n})", "Effacer la sélection ({n})");
        add("Space", "Leertaste", "Espace");
        add("Copy name", "Namen kopieren", "Copier le nom");
        add("Copy names", "Namen kopieren", "Copier les noms");
        add("Copy ID", "ID kopieren", "Copier l'ID");
        add("Copy IDs", "IDs kopieren", "Copier les ID");
        add("Wait until the launcher finishes what it is doing.", "Warte, bis der Launcher fertig ist.", "Attendez que le lanceur ait terminé.");
        add("What's new", "Was ist neu", "Nouveautés");
        add("A new fatyzzz Launcher version is available: ", "Eine neue Version von fatyzzz Launcher ist verfügbar: ", "Une nouvelle version de fatyzzz Launcher est disponible : ");
        add("Starting the new version…", "Neue Version wird gestartet…", "Démarrage de la nouvelle version…");
        add("No permission to write in the folder ", "Keine Schreibrechte im Ordner ", "Pas le droit d'écrire dans le dossier ");
        add(". Download the new version from the project page.", ". Lade die neue Version von der Projektseite.", ". Téléchargez la nouvelle version depuis la page du projet.");
        add("Downloading the launcher ", "Launcher wird geladen: ", "Téléchargement du lanceur ");
        add("The downloaded file differs from the release on GitHub. Try again.", "Die geladene Datei weicht vom Release auf GitHub ab. Versuche es erneut.", "Le fichier téléchargé diffère de la version sur GitHub. Réessayez.");
        add("The downloaded file holds no launcher.", "Die geladene Datei enthält keinen Launcher.", "Le fichier téléchargé ne contient pas de lanceur.");
        add("No sources. Click + Add or Restore built-in.", "Keine Quellen. Klicke auf + Hinzufügen oder Integrierte wiederherstellen.", "Aucune source. Cliquez sur + Ajouter ou Restaurer les sources intégrées.");
        add("Restore built-in", "Integrierte wiederherstellen", "Restaurer les sources intégrées");
        add("built-in · changed", "integriert · geändert", "intégrée · modifiée");
        add("Changed by you · ", "Von dir geändert · ", "Modifiée par vous · ");
        add("A built-in source you changed. \"Restore default\" goes back to the launcher's default.",
            "Eine integrierte Quelle, die du geändert hast. „Standard wiederherstellen“ kehrt zur Vorgabe des Launchers zurück.",
            "Une source intégrée que vous avez modifiée. « Restaurer par défaut » revient à la valeur par défaut du lanceur.");
        add("A source built into the launcher. You can change or remove it; \"Restore built-in\" at the top brings it back at any time.",
            "Eine im Launcher integrierte Quelle. Du kannst sie ändern oder entfernen; „Integrierte wiederherstellen“ oben holt sie jederzeit zurück.",
            "Une source intégrée au lanceur. Vous pouvez la modifier ou la supprimer ; « Restaurer les sources intégrées » en haut la rétablit à tout moment.");
        add("Restore default", "Standard wiederherstellen", "Restaurer par défaut");
        add("Patchbay needs at least one source. Add another one before you remove this one.",
            "Patchbay braucht mindestens eine Quelle. Füge eine andere hinzu, bevor du diese entfernst.",
            "Patchbay a besoin d'au moins une source. Ajoutez-en une autre avant de supprimer celle-ci.");
        add("Remove the source ", "Quelle entfernen: ", "Supprimer la source ");
        add("\n\nIt is built in: \"Restore built-in\" brings it back later.",
            "\n\nSie ist integriert: „Integrierte wiederherstellen“ holt sie später zurück.",
            "\n\nElle est intégrée : « Restaurer les sources intégrées » la rétablira plus tard.");
        add("Back to the launcher's settings.", "Zurück zu den Einstellungen des Launchers.", "Retour aux réglages du lanceur.");
        add("Bring back the built-in sources as the launcher ships them? Your changes to them are dropped; sources you added stay.",
            "Die integrierten Quellen so wiederherstellen, wie der Launcher sie mitbringt? Deine Änderungen daran gehen verloren; selbst hinzugefügte Quellen bleiben.",
            "Rétablir les sources intégrées telles que le lanceur les fournit ? Vos modifications seront perdues ; les sources que vous avez ajoutées restent.");
        add("Built-in sources restored.", "Integrierte Quellen wiederhergestellt.", "Sources intégrées rétablies.");
        add("Click Edit beside a source to change its settings, or + Add to add a new one. The switch turns a source on and off.",
            "Klicke bei einer Quelle auf Bearbeiten, um ihre Einstellungen zu ändern, oder auf + Hinzufügen für eine neue. Der Schalter schaltet eine Quelle ein und aus.",
            "Cliquez sur Modifier à côté d'une source pour changer ses réglages, ou sur + Ajouter pour en ajouter une. L'interrupteur active ou désactive une source.");
        add("Mods and themes move to the new version.", "Mods und Themes werden in die neue Version übernommen.", "Les mods et les thèmes passent à la nouvelle version.");
        // Devices and Themes in the look of the Mods list
        add("Removed from its repository", "Aus dem Repository entfernt", "Retiré de son dépôt");
        add("new version", "neue Version", "nouvelle version");
        add("1 device needs attention", "1 Gerät braucht Aufmerksamkeit", "1 appareil demande votre attention");
        add("{n} devices need attention", "{n} Geräte brauchen Aufmerksamkeit", "{n} appareils demandent votre attention");
        add("removed from the repository", "aus dem Repository entfernt", "retirés du dépôt");
        add("Switch this device on or off", "Dieses Gerät ein- oder ausschalten", "Activer ou désactiver cet appareil");
        add("This build is for another Bitwig than yours.", "Diese Dateiversion ist für ein anderes Bitwig als deines.", "Cette version des fichiers est pour un autre Bitwig que le vôtre.");
        add("Active in Patchbay", "Aktiv in Patchbay", "Actif dans Patchbay");
        add("Installed, not active", "Installiert, nicht aktiv", "Installé, non actif");
        add("local", "lokal", "local");
        add("1 theme needs attention", "1 Theme braucht Aufmerksamkeit", "1 thème demande votre attention");
        add("{n} themes need attention", "{n} Themes brauchen Aufmerksamkeit", "{n} thèmes demandent votre attention");
        add("For an older Bitwig: lacks Bitwig 6's main colours, changes very little", "Für ein älteres Bitwig: Die Hauptfarben von Bitwig 6 fehlen, es ändert sich kaum etwas",
            "Pour un Bitwig plus ancien : sans les couleurs principales de Bitwig 6, il change très peu");
        add("for an older Bitwig", "für ein älteres Bitwig", "pour un Bitwig plus ancien");
        add("Use this theme, or turn themes off", "Dieses Theme verwenden oder Themes ausschalten", "Utiliser ce thème ou désactiver les thèmes");
        add("an older Bitwig", "älteres Bitwig", "Bitwig plus ancien");
        add("Files", "Dateien", "Fichiers");
        add("Added. Turn it on with the switch in its row.", "Hinzugefügt. Schalte es mit dem Schalter in seiner Zeile ein.", "Ajouté. Activez-le avec l'interrupteur de sa ligne.");
        add("Installed. Turn a theme on with the switch in its row.", "Installiert. Schalte ein Theme mit dem Schalter in seiner Zeile ein.", "Installé. Activez un thème avec l'interrupteur de sa ligne.");
        add("update available", "Update verfügbar", "mise à jour disponible");
        add("Your Bitwig and the active Patchbay. Click to choose the Patchbay version.", "Dein Bitwig und das aktive Patchbay. Klicke, um die Patchbay-Version zu wählen.", "Votre Bitwig et le Patchbay actif. Cliquez pour choisir la version de Patchbay.");
        add("General", "Allgemein", "Général");
        add("Appearance", "Erscheinungsbild", "Apparence");
        add("Sources and GitHub", "Quellen und GitHub", "Sources et GitHub");
        add("Backup", "Sicherung", "Sauvegarde");
        add("Advanced", "Erweitert", "Avancé");
        add("Nothing selected", "Nichts ausgewählt", "Rien de sélectionné");
        add("Nothing here. Try another category, list or search.", "Hier ist nichts. Versuche eine andere Kategorie, Liste oder Suche.", "Rien ici. Essayez une autre catégorie, liste ou recherche.");
        add("{n} downloads", "{n} Downloads", "{n} téléchargements");
        add("In use", "In Verwendung", "Utilisé");
        add("today", "heute", "aujourd'hui");
        add("{n} d", "{n} T.", "{n} j");
        add("{n} w", "{n} Wo.", "{n} sem.");
        add("{n} mo", "{n} Mon.", "{n} mois");
        add("{n} y", "{n} J.", "{n} an");
        add("{c} mod", "{c}-Mod", "Mod {c}");
        add("works on your Bitwig {v}", "läuft mit deinem Bitwig {v}", "fonctionne avec votre Bitwig {v}");
        add("not for your Bitwig {v}", "nicht für dein Bitwig {v}", "pas pour votre Bitwig {v}");
        add("Colour theme for Bitwig", "Farbthema für Bitwig", "Thème de couleurs pour Bitwig");
        add("Show the logs", "Logs anzeigen", "Afficher les journaux");
        add("Nothing here. Try another list or search, or find more in Browse.", "Hier ist nichts. Versuche eine andere Liste oder Suche, oder finde mehr unter Browse.", "Rien ici. Essayez une autre liste ou recherche, ou trouvez-en plus dans Browse.");
        add("Requirements", "Abhängigkeiten", "Dépendances");
        add("Install failed", "Installation fehlgeschlagen", "Échec de l'installation");
        add("Invalid manifest", "Ungültiges Manifest", "Manifeste invalide");
        add("Missing mod", "Mod fehlt", "Mod manquant");
        add("Withdrawn", "Zurückgezogen", "Retiré");
        add("Can't load", "Lädt nicht", "Ne se charge pas");
        add("can't load", "lädt nicht", "ne se charge pas");
        add("Can't load with your Bitwig: ", "Lädt nicht mit deinem Bitwig: ", "Ne se charge pas avec votre Bitwig : ");
        add("needs {x}", "braucht {x}", "nécessite {x}");
        add("needed by {x}", "gebraucht von {x}", "requis par {x}");
        add("Light appearance. Off: the dark look in the style of Minimal Dark. The switch at the lower left of the window does the same.", "Helles Erscheinungsbild. Aus: das dunkle Aussehen im Stil von Minimal Dark. Der Schalter unten links im Fenster macht dasselbe.", "Apparence claire. Désactivé : l'apparence sombre dans le style Minimal Dark. L'interrupteur en bas à gauche de la fenêtre fait la même chose.");
        // launcher: My gear / Browse, starting Bitwig, finding a faulty mod
        add("Click a column's head to sort", "Klicke auf einen Spaltenkopf, um zu sortieren", "Cliquez sur l'en-tête d'une colonne pour trier");
        add("Can't reach GitHub. Showing what's installed.", "GitHub ist nicht erreichbar. Angezeigt wird, was installiert ist.", "GitHub est injoignable. Affichage de ce qui est installé.");
        add("by type", "nach Typ", "par type");
        add("Listed: ", "Aufgelistet: ", "Listés : ");
        add("downloaded: ", "geladen: ", "téléchargés : ");
        add("updates: ", "Updates: ", "mises à jour : ");
        add("Bitwig not detected", "Bitwig nicht erkannt", "Bitwig non détecté");
        add("detected Bitwig ", "erkanntes Bitwig ", "Bitwig détecté ");
        add("installed: ", "installiert: ", "installés : ");
        add("no active theme", "kein aktives Theme", "aucun thème actif");
        add("active: ", "aktiv: ", "actif : ");
        add("The guide is in English only.", "Die Anleitung gibt es nur auf Englisch.", "Le guide n'existe qu'en anglais.");
        add("Add mods…", "Mods hinzufügen…", "Ajouter des mods…");
        add("Install mods from ZIP files on this computer, like Add Mod in Patchbay", "Mods aus ZIP-Dateien auf diesem Computer installieren, wie Add Mod in Patchbay", "Installer des mods depuis des fichiers ZIP sur cet ordinateur, comme Add Mod dans Patchbay");
        add("Local", "Lokal", "Local");
        add("Choose mod ZIP files", "Mod-ZIP-Dateien wählen", "Choisir des fichiers ZIP de mods");
        add("Added: ", "Hinzugefügt: ", "Ajoutés : ");
        add(" and ", " und ", " et ");
        add(" more", " weitere", " de plus");
        add("Start Bitwig", "Bitwig starten", "Démarrer Bitwig");
        add("Quits Bitwig (it asks to save), then starts it with the mods switched on.", "Beendet Bitwig (es fragt nach dem Speichern) und startet es dann mit den eingeschalteten Mods.", "Quitte Bitwig (il propose d'enregistrer), puis le redémarre avec les mods activés.");
        add("My gear", "My gear", "My gear");
        add("Browse", "Browse", "Browse");
        add("Other ways to start", "Andere Startarten", "Autres façons de démarrer");
        add("Open Patchbay", "Patchbay öffnen", "Ouvrir Patchbay");
        add("Start Bitwig without mods", "Bitwig ohne Mods starten", "Démarrer Bitwig sans mods");
        add("Check mods with this Bitwig", "Mods mit diesem Bitwig prüfen", "Vérifier les mods avec ce Bitwig");
        add("Find the faulty mod…", "Fehlerhaften Mod finden…", "Trouver le mod défectueux…");
        add("Open the launcher's Discord channel", "Discord-Kanal des Launchers öffnen", "Ouvrir le canal Discord du lanceur");
        add("Help: report a problem, project page, Discord", "Hilfe: Problem melden, Projektseite, Discord", "Aide : signaler un problème, page du projet, Discord");
        add("Guide: how to use the launcher", "Anleitung: So benutzt du den Launcher", "Guide : comment utiliser le lanceur");
        add("Backup restored.", "Sicherung wiederhergestellt.", "Sauvegarde restaurée.");
        add("Light appearance. Off: the dark look in the style of Minimal Dark.", "Helles Erscheinungsbild. Aus: das dunkle Aussehen im Stil von Minimal Dark.", "Apparence claire. Désactivé : l'apparence sombre dans le style Minimal Dark.");
        add("Patchbay is open: close it first, it holds the mod list.", "Patchbay ist offen: Schließe es zuerst, es hält die Mod-Liste.", "Patchbay est ouvert : fermez-le d'abord, il garde la liste des mods.");
        add("Bitwig is running. Quit it (it asks to save) and start it again with the mods?", "Bitwig läuft. Beenden (es fragt nach dem Speichern) und mit den Mods neu starten?", "Bitwig est en cours d'exécution. Le quitter (il propose d'enregistrer) et le redémarrer avec les mods ?");
        add("Quitting Bitwig…", "Bitwig wird beendet…", "Fermeture de Bitwig…");
        add("Starting Bitwig…", "Bitwig wird gestartet…", "Démarrage de Bitwig…");
        add("Bitwig is still running (a save dialog?). Quit it and try again.", "Bitwig läuft noch (ein Speichern-Dialog?). Beende es und versuche es erneut.", "Bitwig tourne encore (une fenêtre d'enregistrement ?). Quittez-le et réessayez.");
        add("Preparing the mods and starting Bitwig…", "Mods werden vorbereitet und Bitwig wird gestartet…", "Préparation des mods et démarrage de Bitwig…");
        add("Bitwig didn't start. Details: ", "Bitwig ist nicht gestartet. Details: ", "Bitwig n'a pas démarré. Détails : ");
        add("Bitwig is starting…", "Bitwig startet…", "Bitwig démarre…");
        add("Bitwig closed right after starting. The error comes from:", "Bitwig hat sich direkt nach dem Start geschlossen. Der Fehler kommt von:", "Bitwig s'est fermé juste après le démarrage. L'erreur vient de :");
        add("Bitwig closed right after starting and its log names no mod. Find the faulty mod (a few starts)?", "Bitwig hat sich direkt nach dem Start geschlossen, und sein Protokoll nennt keinen Mod. Den fehlerhaften Mod finden (einige Starts)?", "Bitwig s'est fermé juste après le démarrage et son journal ne cite aucun mod. Trouver le mod défectueux (quelques démarrages) ?");
        add("The first start is without mods, to see whether a mod is the cause at all.", "Der erste Start ist ohne Mods, um zu sehen, ob überhaupt ein Mod die Ursache ist.", "Le premier démarrage se fait sans mods, pour voir si un mod est bien en cause.");
        add("without mods", "ohne Mods", "sans mods");
        add("Bitwig closes even without mods, so a mod isn't the cause.", "Bitwig schließt sich auch ohne Mods, also ist kein Mod die Ursache.", "Bitwig se ferme même sans mods : ce n'est donc pas un mod qui en est la cause.");
        add("Bitwig still closes with {mod} switched off: the problem may be in more than one mod, or outside the mods.", "Bitwig schließt sich auch mit ausgeschaltetem {mod}: Das Problem kann in mehr als einem Mod liegen oder außerhalb der Mods.", "Bitwig se ferme encore avec {mod} désactivé : le problème peut venir de plusieurs mods, ou d'ailleurs que les mods.");
        add("Bitwig's log says:", "Bitwigs Protokoll sagt:", "Le journal de Bitwig indique :");
        add("Bitwig's log names no reason.", "Bitwigs Protokoll nennt keinen Grund.", "Le journal de Bitwig n'indique aucune raison.");
        add("Open the log", "Protokoll öffnen", "Ouvrir le journal");
        add("Bitwig closed right after starting: the problem is in this half.", "Bitwig hat sich direkt nach dem Start geschlossen: Das Problem steckt in dieser Hälfte.", "Bitwig s'est fermé juste après le démarrage : le problème est dans cette moitié.");
        add("Switch off and start", "Ausschalten und starten", "Désactiver et démarrer");
        add("Leave them", "So lassen", "Les laisser");
        add("Every switched-on mod loads with your Bitwig.", "Jeder eingeschaltete Mod lädt mit deinem Bitwig.", "Chaque mod activé se charge avec votre Bitwig.");
        add("Too few mods to search.", "Zu wenige Mods für eine Suche.", "Trop peu de mods pour une recherche.");
        add("Bitwig starts a few times (about {n}), each time with half of the suspected mods. After each start you say whether the problem is there. Your mod list stays as it is.", "Bitwig startet einige Male (etwa {n}), jedes Mal mit der Hälfte der verdächtigen Mods. Nach jedem Start sagst du, ob das Problem da ist. Deine Mod-Liste bleibt, wie sie ist.", "Bitwig démarre quelques fois (environ {n}), chaque fois avec la moitié des mods suspects. Après chaque démarrage, vous indiquez si le problème est présent. Votre liste de mods reste telle quelle.");
        add("Switch it off", "Ausschalten", "Le désactiver");
        add("Leave it", "So lassen", "Le laisser");
        add("The problem is in: ", "Das Problem liegt in: ", "Le problème vient de : ");
        add("(Or in a mod it needs.)", "(Oder in einem Mod, den er braucht.)", "(Ou d'un mod dont il a besoin.)");
        add("The problem is there", "Das Problem ist da", "Le problème est là");
        add("The problem is gone", "Das Problem ist weg", "Le problème a disparu");
        add("Stop", "Stopp", "Arrêter");
        add("Step ", "Schritt ", "Étape ");
        add("Bitwig runs with {n} of the suspected mods. See whether the problem is there, then come back here.", "Bitwig läuft mit {n} der verdächtigen Mods. Sieh nach, ob das Problem da ist, und komm dann hierher zurück.", "Bitwig tourne avec {n} des mods suspects. Vérifiez si le problème est présent, puis revenez ici.");
        add("Open the panel", "Seitenleiste öffnen", "Ouvrir le panneau");
        add("Fold the panel to icons", "Seitenleiste auf Symbole einklappen", "Réduire le panneau aux icônes");
    }

    /** "<mod> needs <id> [min version]" in the language in use; installedVersion is null when the needed mod is absent. */
    static String needs(String mod, String id, String minVersion, String installedVersion) {
        boolean min = minVersion != null, absent = installedVersion == null;
        return switch (lang()) {
            case "de" -> mod + " benötigt „" + id + "“" + (min ? " in Version " + minVersion + " oder neuer" : "")
                + (absent ? ", das in dieser Installation fehlt." : "; installiert ist " + installedVersion + ". Aktualisiere Patchbay.");
            case "fr" -> mod + " nécessite « " + id + " »" + (min ? " en version " + minVersion + " ou plus récente" : "")
                + (absent ? ", absent de cette installation." : " ; la version installée est " + installedVersion + ". Mettez Patchbay à jour.");
            default -> mod + " needs \"" + id + "\"" + (min ? " " + minVersion + " or newer" : "")
                + (absent ? ", which isn't in this install." : "; " + installedVersion + " is installed. Update Patchbay.");
        };
    }
}
