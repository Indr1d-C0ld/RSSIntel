# RSSIntel per Android

App nativa per il proprio portale [RSSIntel](../README.md): bollettino, ricerca,
allerte con notifiche, lettura, preferiti, annotazioni e catture, con lo stesso
utente e gli stessi permessi del sito.

![Bollettino, articolo, ricerca e novità](schermate/telefono.webp)

Kotlin e Jetpack Compose, Android 9 o successivo, circa 4 MB. Nessun servizio
esterno: l'app parla soltanto con l'indirizzo che le si dà. Niente Firebase,
niente statistiche, niente pubblicità.

## Che cosa fa

**Oggi** — il bollettino del giorno, con le stesse regole di `bollettino.php`:
prima le allerte, poi specialistiche, istituzionali e d'analisi, in coda il flusso
generalista e la salute delle fonti. Frecce e calendario per gli altri giorni, e la
lettura in ordine di tempo per giorno, settimana o mese.

**Cerca** — la sintassi FTS5 del portale (`AND`, `OR`, `NOT`, `"frase esatta"`,
`inizio*`), filtri per periodo, fonte, categoria e affidabilità, estratti con le parole
evidenziate. Una ricerca si salva con un tocco e diventa allerta, dopo aver visto
quante segnalazioni avrebbe dato negli ultimi 14 giorni. Il testo selezionato o
condiviso da un'altra app si cerca direttamente («Cerca in RSSIntel»).

**Novità** — le segnalazioni raccolte per allerta: si scorre una riga per segnarla
vista, con «Annulla». Per ogni allerta si sceglie se avvisare subito, nel
riepilogo o mai, si mette in pausa e si dà una scadenza. Sono le stesse
preferenze del [bot Telegram](../README.md#bot-telegram): cambiate da una parte,
valgono anche dall'altra.

**Articolo** — si scorre da uno all'altro di lato, senza tornare all'elenco.
Carattere e corpo a scelta, lettura ad alta voce nella lingua del testo con il
paragrafo evidenziato, traduzione con l'app che si ha sul telefono. Toccando un
paragrafo lo si copia, lo si condivide o lo si annota come citazione.

**Preferiti, annotazioni, catture, numeri, fonti** — tutto quello che il ruolo
permette sul portale. Le catture a pagina intera, alte migliaia di pixel, si
aprono in un visore che carica solo la parte visibile.

**Fuori rete** — ciò che si è già visto resta leggibile, con una fascia che dice di
quando è la copia; «Leggi fuori rete» scarica gli articoli del giorno.

![Allerta, notifiche e widget](schermate/allerte.webp)

**Notifiche** — un controllo periodico (ogni 15 minuti, mezz'ora, un'ora o più, a
scelta) chiede al server solo un riassunto, meno di un kilobyte. Le allerte
«subito» suonano una per una, quelle «nel riepilogo» arrivano in un solo avviso
silenzioso. Nella tendina c'è «Vista», che la segna anche sul server.

**Widget** — le segnalazioni nuove e gli ultimi articoli delle fonti mirate.

**Tablet e schermi larghi** — elenco e articolo affiancati.

![Due pannelli su schermo largo](schermate/largo.webp)

I **sei temi** sono quelli del portale: l'app segue quello scelto lì, oppure uno
proprio del telefono, anche diverso quando Android è in modalità scura.

![Samizdat, Archivio di Stato, Redacted, Telex, Neutro](schermate/temi.webp)

## Installare

1. Dal telefono, scaricare `RSSIntel-Android-<versione>.apk` dalla
   [pagina delle release](https://github.com/Indr1d-C0ld/RSSIntel/releases/latest).
2. Aprirlo e consentire l'installazione da quella fonte, se Android lo chiede.
3. Al primo avvio scrivere l'indirizzo del proprio portale
   (`https://esempio.org/rssintel`), poi utente e password.

L'APK pubblicato non contiene l'indirizzo di nessun server. Per controllarlo prima di
installarlo, `sha256sum` va confrontato con l'impronta scritta nella release, e
`apksigner verify --print-certs` deve dare questo certificato (SHA-256):

```
88fa3407933df22a333e3740f4490cab66a6531c0d5a340b9ef55678c1c320c4
```

Chi preferisce può [compilarla da sé](#compilare), con una chiave propria.

## Che cosa serve sul server

`webapp/api.php`, insieme a `lib.php`, `profile.php`, `users.php` e `item.php` della
stessa versione. La tabella dei dispositivi (`app_tokens`) si crea da sola al primo
accesso dall'app; non c'è altro da configurare.

- **HTTPS**: l'app rifiuta gli indirizzi in chiaro (fa eccezione la macchina di
  sviluppo vista dall'emulatore, `10.0.2.2`).
- **Aggiornamenti** (facoltativo): se in `config.php` si imposta `apk_dir`, l'app
  trova lì `RSSIntel-Android-<versione>.apk`, lo segnala in Altro e lo scarica.
  Lo installa Android, che accetta solo la stessa chiave di firma: per l'app presa
  dalle release, nella cartella va messo l'APK delle release successive.

## Accesso e sicurezza

- Si entra con utente e password del portale, con lo stesso limite di tentativi.
  La password non resta sul telefono: il server rilascia un gettone casuale di
  256 bit per quel dispositivo, e nel database ne conserva solo l'impronta SHA-256.
- Sul telefono il gettone è cifrato con una chiave dell'Android Keystore ed è
  escluso dai backup.
- Vale 90 giorni dall'ultimo uso. Si revoca dal Profilo del portale o dall'app
  («Dispositivi collegati»); cambiare la password scollega tutte le app.
- I ruoli li controlla il server a ogni richiesta: un `reader` non scrive, solo
  un `admin` tocca le fonti.
- L'app non segue i rinvii verso altri host: il gettone non esce dal server scelto.
- L'API non usa sessioni PHP, e il controllo periodico non lascia righe nel log
  accessi: con l'app in tasca il disco del server continua a riposare.

## Compilare

Servono JDK 21 e Android SDK (piattaforma 37.0, build-tools 36 o successivi).

```bash
cd app-android
./compila.sh --chiave     # una volta sola: crea la chiave di firma
echo 'RSSINTEL_SERVER=https://esempio.org/rssintel' >> ~/.config/rssintel-android/ambiente
./compila.sh              # prove, R8, firma: dist/RSSIntel-Android-<versione>.apk
```

`RSSINTEL_SERVER` è facoltativo: è l'indirizzo proposto al primo avvio. Chiave,
password e indirizzo stanno fuori dal repository, in `~/.config/rssintel-android/`.
`./compila.sh --pubblica` ignora quell'indirizzo, controlla che non sia rimasto
nell'APK e lo mette in `dist/pubblica/`: è quello delle release.
**Fare una copia della chiave**: senza, gli aggiornamenti non si installano sopra
l'app già presente.

## Struttura

| File | Contenuto |
|---|---|
| `Base.kt`, `Dati.kt` | formati, preferenze, modelli delle risposte |
| `Api.kt` | gettone cifrato, copie per la lettura fuori rete, chiamate all'API |
| `Rssintel.kt` | stato dell'app (ViewModel) e azioni |
| `Tema.kt`, `Ui.kt` | sei tavolozze e componenti comuni |
| `MainActivity.kt` | accesso, navigazione, due pannelli |
| `Schermat*.kt` | le schermate |
| `Sentinella.kt`, `Widget.kt` | controllo periodico, notifiche, widget |
| `Voce.kt` | lettura ad alta voce |
| `strumenti/prova_api.py` | collaudo dell'API |

## Prove

`./gradlew testDebugUnitTest` prova le funzioni di base. L'API si collauda su una
**copia** dell'installazione, mai su quella vera (lo script crea e cancella dati):

```bash
python3 strumenti/prova_api.py --url http://127.0.0.1:8194 --db /percorso/copia/rssintel.db
```

Sono 111 prove: confronta bollettino, ricerca, lettura e novità con le pagine del
portale, poi scritture, ruoli, revoche e richieste ostili. Conviene farle girare con
lo stesso server web dell'installazione: il server incorporato di PHP si comporta
diversamente da Apache, per esempio con l'intestazione `Authorization`.

## Licenze

GPL-3.0-or-later come il resto del progetto. Il carattere IBM Plex Mono è distribuito
con la SIL Open Font License ([licenze/OFL-plexmono.txt](licenze/OFL-plexmono.txt)).
