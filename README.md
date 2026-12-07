# tEoE Map — the Eye of Everything

Mod Fabric **client-only** per Minecraft **1.21.11**, **26.1.2** e **26.2** (un jar per versione). Registra i chunk visitati, li classifica come nuovi o vecchi (NEW / OLD / OLD_GEN) e li mostra su una mappa su larga scala, con overlay tra Nether e Overworld. Pensato per la ricerca di basi.

## Documentazione

In [`docs/`](docs/):
- [`docs/GUIDE.md`](docs/GUIDE.md) — guida al codice, una sezione per componente
- [`docs/PLAN.md`](docs/PLAN.md) — processo, stato dei WP, backlog e registro decisioni
- [`docs/packages/`](docs/packages/) — un file per work package (modello in `WP-TEMPLATE.md`)
- [`docs/API.md`](docs/API.md) — API per le mod esterne; [`docs/TRAIL_PLANNER.md`](docs/TRAIL_PLANNER.md) — planner delle trail

## Comandi

```sh
./gradlew build                   # compila e testa tutte le versioni; jar in versions/<versione>/build/libs/
./gradlew test                    # esegue i test JUnit 5 (su tutte le versioni)
./gradlew :1.21.11:runClient      # avvia il client di sviluppo di una versione (anche :26.1.2, :26.2)
./gradlew :1.21.11:runClient -PwithBaritone  # lo stesso, con Baritone (di Meteor) nel client di sviluppo
./gradlew "Reset active project"  # Stonecutter: torna alla versione di git (1.21.11), prima di ogni commit
```

Un solo sorgente per tutte le versioni di Minecraft, con [Stonecutter](https://stonecutter.kikugie.dev): i jar si
chiamano `teoe_map-<versione>+<minecraft>.jar`. Per compilare serve il **JDK 25** (Gradle 9.8.2, Fabric Loom 1.19);
il jar della 1.21.11 gira con Java 21, quelli delle 26.x con Java 25. Dettagli in `docs/GUIDE.md` §2.

I comandi di debug `/teoemap` (dati sintetici, statistiche, diagnostica, prova dell'API) sono nascosti: esistono solo
avviando il gioco con l'opzione JVM `-Dteoe_map.debugCommands=true`. Fa eccezione `/teoemap elytra dump [raggio]`,
sempre disponibile: scrive una fotografia del pilota elytra in `<cartella del gioco>/teoe_map/diagnostics/`.

Dipendenze a runtime, della stessa versione di Minecraft del jar: Fabric Loader (0.19.5 per la 1.21.11, 0.20.1 per
le 26.x) e Fabric API; Mod Menu facoltativo (Cloth Config non serve più). Baritone non serve: la navigazione elytra nel
Nether (pathfinder, pilota e decollo) è integrata nella mod. Se Baritone è installato (anche quello dentro Meteor
Client) si può scegliere di volare con lui (*Motore dell'elytra*, sotto).

## Configurazione

Le opzioni si cambiano dalla schermata della mod, che si apre dal bottone con l'ingranaggio della mappa aperta o, se
c'è Mod Menu, da *Mod Menu → tEoE Map → Configura* (anche dal menu principale, senza un mondo), e stanno in
`config/teoe_map.json`. Ogni voce ha un tooltip breve (col cursore sul nome); qui ci sono le spiegazioni. Le categorie,
una scheda ciascuna, sono Colori, Overlay, Mappa, Minimappa, Navigazione ed Elytra; i gruppi (i colori di ogni
dimensione, gli stati delle trail, il *Trail follower*) si aprono e chiudono con un click sull'intestazione. Il bottone
↺ di ogni riga rimette il default. Le modifiche valgono con *Fatto*; *Annulla* ed `ESC` chiudono senza cambiare nulla.
Un valore non valido (lettere, fuori intervallo) colora il campo di rosso e blocca *Fatto*. I numeri decimali si
scrivono con il punto o con la virgola, i colori come `#AARRGGBB` (o `#RRGGBB`, opaco). Aperta dalla mappa, alla
chiusura la mappa si riapre com'era.

In Opzioni → Controlli ci sono tre tasti: *Apri/chiudi la mappa* (`M`), *Vista successiva* (`V`) e *Navigazione:
pausa/riprendi* (`C`; è anche il tasto vanilla *Salva hotbar*, che agisce solo in creativa con un numero: Controlli lo
segna in rosso, ma funzionano entrambi). La mappa si centra sul giocatore a ogni apertura e a ogni cambio di vista, e
lo zoom di ogni vista resta. *Nascondi coordinate* e *Minimappa attiva* si cambiano dalla schermata delle opzioni; salta goal e annulla
azione stanno nel menu del goal e sul click della rotellina, i pin si mettono con Ctrl + click della rotellina (sotto).

### Mappa

- **Priorità degli stati** (fissa): con lo zoom lontano una cella contiene più chunk e prende il colore del primo stato
  presente nell'ordine Nuovi > Vecchi (pre-1.12) > Vecchi (caricati da poco) > Vecchi.
- **Cella sotto il cursore** (sempre attiva, solo nella mappa grande): si evidenzia il chunk sotto il cursore;
  nell'overlay il chunk del Nether se sei nel Nether, altrimenti quello dell'Overworld.
- **Legenda e bottoni** della mappa aperta stanno nella stessa posizione scelta per la minimappa (*Minimappa →
  Posizione*, nascosta a mappa aperta): sopra, in un riquadro, il lucchetto, il bottone delle viste, quello della
  navigazione, quello delle opzioni e *Disegna*, sotto la legenda. Un click nel riquadro fuori dai bottoni non fa
  nulla. In alto e al
  centro i bottoni stanno fermi e la legenda, che cambia altezza con la vista e con le celle presunte delle trail, cresce
  verso il basso. In basso il blocco sta sopra la barra e la riga di stato delle code e si alza quando la legenda si
  allunga (al centro solo se la legenda non ci sta).
- **Bottone delle viste** (a destra del lucchetto): mostra la lettera della vista attuale (`O` Overworld, `N` Nether,
  `E` End, `+` overlay, `C` dimensione custom); un click passa alla vista successiva, come `V`, e il tooltip dice quale.
- **Bottone della navigazione** (a destra del bottone delle viste): mette in pausa e riprende la navigazione, come il
  tasto *pausa/riprendi* (`C`), con gli stessi messaggi. Con la navigazione attiva mostra le barre della pausa
  (colorate), in pausa il triangolo del play.
- **Bottone delle opzioni** (l'ingranaggio, a destra del bottone della navigazione): chiude la mappa e apre la schermata delle opzioni;
  chiudendola (*Fatto* o *Annulla*) la mappa si riapre com'era.
- **Lucchetto** (sopra la legenda, a sinistra del bottone delle viste): blocca la camera sul giocatore, che resta
  seguito mentre si muove; un altro click la sblocca. Da bloccata il trascinamento non sposta la mappa e lo zoom resta sul giocatore;
  Shift + trascinamento, selezione a poligono e menu funzionano come sempre. Vale per tutte le viste, resta chiudendo la mappa e si toglie
  alla disconnessione. In una vista che non può mostrare il giocatore la camera sta ferma.
- **Selezione d'area** (Shift + trascinamento, al rilascio il menu dell'area): può essere più grande dello schermo.
  Durante il trascinamento il primo angolo resta fermo sul suo chunk: con la rotellina si allontana o si avvicina la
  mappa, e portando il cursore vicino a un bordo la mappa scorre, più veloce più si è vicini al bordo (negli angoli in
  diagonale). Vale anche col lucchetto: la camera resta libera finché dura la selezione e al rilascio torna sul
  giocatore. I limiti delle azioni (screenshot, trail, riempimento, goal) restano quelli di sempre.
- **Selezione a poligono** (Ctrl + click): ogni Ctrl + click mette un vertice sull'angolo di chunk più vicino; tra un
  click e l'altro la mappa si sposta, si zooma e scorre al bordo come sempre, anche col lucchetto. Si chiude con un
  click sul primo vertice (che si ingrandisce quando il click lo chiuderebbe) o con un doppio click, con almeno 3
  vertici (al massimo 64); poi si apre il menu dell'area, con i chunk dentro. Ctrl + click destro toglie l'ultimo
  vertice, ESC annulla (con un menu aperto, prima chiude il menu); Shift + trascinamento sostituisce il poligono con un
  rettangolo. Un chunk è dentro se il suo centro è dentro; un poligono che si incrocia è accettato (le zone coperte due
  volte sono fuori). Le tre azioni d'area lavorano solo dentro il poligono: lo *Screenshot* è l'immagine del
  rettangolo che lo contiene con il fuori trasparente, *Carica l'area* fa righe solo sui chunk dentro (in un poligono a
  "U" una riga ha due tratti, collegati in linea retta), *Carica in OW le trail del Nether* ignora le trail fuori. I
  limiti d'area valgono sul rettangolo che contiene il poligono.
- **Tasti a mappa aperta**: accovacciarsi e scattare non arrivano al giocatore (Shift e Ctrl servono alla mappa),
  qualunque tasto sia assegnato e anche con le opzioni *a interruttore* (lo stato dell'interruttore resta quello di
  quando la mappa si è aperta); WASD e salto funzionano come sempre. Aprendo la mappa mentre sei accovacciato ti alzi;
  uno scatto già in corso finisce quando smetti di andare avanti (il doppio W continua a far scattare). Il pilota
  elytra, quando deve accovacciarsi per atterrare, lo fa anche a mappa aperta.
- **Pin**: una bandierina che segna un punto al volo, senza nome né colore (per qualcosa da ricordare con un nome
  c'è il checkpoint). **Ctrl + click della rotellina** (anche con Shift) mette un pin sul blocco sotto il cursore,
  nella dimensione della vista (anche End e dimensioni custom); nell'overlay va nella dimensione in cui sei (dal Nether
  con le coordinate ÷8; dall'End non si può). Il **click della rotellina** su un pin lo toglie subito, senza
  conferma. Le stesse cose si fanno dal menu del tasto destro (*Aggiungi un pin*, *Rimuovi il pin*). Su un pin Ctrl +
  rotellina non ne aggiunge un altro; se sopra il pin c'è un goal o un checkpoint, la rotellina agisce su quello (sono
  disegnati sopra) e Ctrl + rotellina aggiunge comunque un pin. Passando sopra un pin il tooltip mostra le sue
  coordinate. I pin si salvano per mondo (`teoe_map/<mondo>/pins.json`), si vedono in tutte le viste, nell'overlay
  (quelli del Nether ×8, con un puntino viola alla base) e nella minimappa. Allontanando lo zoom i pin troppo vicini
  si diradano (resta il più recente): non spariscono. *Mostra i pin* (categoria Mappa, acceso di default), spento, li
  nasconde dalla mappa e dalla minimappa e non si possono togliere con la rotellina; aggiungerli funziona ancora.
- **Checkpoint e pin negli screenshot** (*Checkpoint negli screenshot* e *Pin negli screenshot*, categoria Mappa,
  accese di default): lo *Screenshot* di un'area disegna sopra i chunk i checkpoint (il rombo, senza nome) e i pin
  (anche quelli delle mod con la loro icona) che ci stanno dentro, come sulla mappa; nell'overlay quelli del Nether
  hanno il bordo o il puntino viola. Hanno una grandezza fissa in pixel dell'immagine (rombo di 7 px, pin di 12 px):
  in uno screenshot ridotto di un'area enorme sono piccoli rispetto all'area. I goal di navigazione non compaiono
  mai; *Mostra i pin* non conta.
- **Highway** (gruppo *Highway* della categoria Mappa, chiuso di default: *Mostra le highway*, acceso di default, e
  *Colore*, `#AARRGGBB` con la trasparenza, bianco semitrasparente di default): linee sottili sulla mappa e nella minimappa,
  sopra i chunk e sotto pin, checkpoint e goal. Si leggono da `config/teoe_map_highways.json`, che al primo avvio
  contiene i due assi e le due diagonali da bordo a bordo del mondo, in tutte le dimensioni. Per aggiungere una
  highway secondaria si aggiunge una riga, per esempio
  `{"name": "Anello 1k", "dims": ["the_nether"], "points": [[-1000,-1000],[1000,-1000],[1000,1000],[-1000,1000],[-1000,-1000]], "color": "#C0FF8000"}`:
  `points` sono i vertici (almeno due, in blocchi della dimensione), `dims` le dimensioni (senza, tutte), `color`
  facoltativo (`#AARRGGBB`; senza, il *Colore* della config). Il file si rilegge entrando in un mondo; se non è valido compare un errore in chat e
  nessuna linea, e il file resta com'è. Nell'overlay le highway solo del Nether stanno ×8.
- **Modalità disegno** (bottone *Disegna*, la matita in fondo alla riga dei bottoni): legenda e bottoni lasciano il
  posto a una colonna nella stessa posizione (il lato e l'altezza della minimappa), in un riquadro, con *Segmento*,
  *Retta* (infinita, passa per i due punti), *Rettangolo*, *Cerchio* e, in fondo, *Esci*. Si sceglie una forma (un altro click sulla stessa la toglie) e la si disegna con due
  click sulle celle: il primo click mette il primo punto, poi la forma segue il cursore e il secondo click la salva;
  la forma resta scelta per disegnarne un'altra. Le forme stanno sulle celle dei chunk: il rettangolo va da una cella
  all'altra, il cerchio ha il centro nella prima cella e il raggio fino alla seconda. Finché non si sta disegnando, il
  trascinamento sposta la mappa (anche col lucchetto); durante il disegno no, e la mappa scorre portando il cursore
  vicino a un bordo; la rotellina zooma sempre. In modalità disegno si disegna soltanto: niente selezioni d'area,
  poligoni, menu, goal o pin. Il **tasto destro su una forma** apre *Modifica…* (colore e spessore di segmenti e
  rette, riempimento di rettangoli e cerchi, con la trasparenza) ed *Elimina*; passando sopra una forma (senza una
  forma a metà) si vede in azzurro quella che il tasto destro aprirebbe: il bordo di rettangoli e cerchi, un contorno
  attorno a segmenti e rette. Rettangoli e cerchi hanno sempre un bordo di 1 px del loro colore, opaco, anche con un
  riempimento quasi trasparente (il cerchio a scalini, come le celle). Click destro o ESC annullano la forma
  a metà; ESC poi esce dalla modalità, che si spegne anche chiudendo la mappa. Una forma va nella dimensione della
  vista; nell'overlay si disegna sempre sui chunk dell'Overworld e la forma va nella dimensione in cui sei: dal Nether
  è una forma del Nether con celle di 2 × 2 blocchi (il chunk dell'Overworld portato nel Nether), che nella vista
  Nether si vede a quella precisione e nell'overlay torna esattamente sui chunk dell'Overworld; dall'End non si può.
  Le forme si salvano per mondo (`teoe_map/<mondo>/drawings.json`) e si vedono in tutte le viste giuste, nell'overlay
  (quelle del Nether ×8) e nella minimappa, sempre. Gruppo *Disegni* della categoria Mappa (chiuso di default), lo
  stile delle forme nuove: *Colore di default delle linee*, *Spessore di default delle linee* (in pixel, uguale a ogni
  zoom) e *Riempimento di default delle forme*; le forme già fatte tengono il loro stile (si cambia col tasto destro).
- **Colori**: ARGB (l'alpha è la trasparenza) per dimensione e stato; le dimensioni custom usano i colori
  dell'Overworld.
- **Nascondi coordinate** (spenta di default): per giocare o registrare senza mostrare dove sei. Tutti i testi della
  mappa mostrano `???` al posto delle coordinate di blocchi e chunk: barra in basso (`Nether: ???,???   L1`, e
  nell'overlay `Overworld: ???,???   Nether: ???,???   L1`), intestazione del menu del punto, tooltip di checkpoint e goal, schermate del
  checkpoint e della spirale, messaggi di navigazione, etichette delle azioni in coda ("Vai a ??? ???",
  "Spirale da ??? ??? (5 giri)"). *Copia coordinate* continua a copiare le coordinate vere negli appunti (la conferma
  dice solo "Coordinate copiate"); code, checkpoint, file, log e API restano con le coordinate vere. Non si nascondono
  la schermata F3, l'HUD di altre mod, i messaggi già in chat né le coordinate scritte nei nomi dei checkpoint.

**Messaggi:** la mod non usa toast. Errori e rifiuti arrivano in chat in rosso; conferme (coordinate copiate,
checkpoint creato, pin aggiunto o rimosso, azione accodata, goal saltato) e avanzamenti (screenshot, lettura delle trail) nell'action bar,
sopra la hotbar, visibile anche a mappa aperta. Quando *Finisci qui* (o la fine di una trail) disconnette, il
messaggio va solo nel log del gioco.

### Import da XaeroPlus

In fondo alla scheda Mappa, **Importa da XaeroPlus…** porta nella mappa i chunk che XaeroPlus ha già classificato. Il
bottone funziona solo in un mondo (dal menu principale è spento): l'import scrive nella mappa del mondo in cui sei.
Servono i database che XaeroPlus salva con *Save/Load … to Disk* attivo nei suoi moduli, nella cartella del mondo di
Xaero: `xaero/world-map/<mondo>/` nella cartella del gioco con Xaero's World Map recente, `XaeroWorldMap/<mondo>/` con le
versioni vecchie (`<mondo>` è `Multiplayer_<server>`, per esempio `Multiplayer_2b2t.org`, o il nome del mondo in
singleplayer). Si leggono sempre **tutti** i database che ci sono, nello stesso modo per ogni server (un database c'è
solo se il suo modulo di XaeroPlus era attivo):

| Database di XaeroPlus | Diventa |
|---|---|
| `XaeroPlusPaletteNewChunks.db` (Palette NewChunks) | Nuovi |
| `XaeroPlusPaletteNewChunksInverse.db` (Palette NewChunks, chunk analizzati e non nuovi) | Vecchi |
| `XaeroPlusOldChunks.db` (OldChunks) | Vecchi (pre-1.12) |
| `XaeroPlusOldBiomes.db` (OldBiomes: biomi della 1.12.2 col seed di 2b2t, utile solo su 2b2t; solo Overworld) | Vecchi (pre-1.12) |

I database dei liquidi (`XaeroPlusNewChunks*.db`) e `ModernChunks` non si leggono. Un chunk che XaeroPlus dà nuovo e
di generazione vecchia, o nuovo e non nuovo, si scarta. Le celle che tEoE ha già **non cambiano**: l'import riempie
solo quelle vuote (vince sempre la prima classificazione). La finestra elenca le cartelle di `xaero/world-map` e di
`XaeroWorldMap` con i database (quelle di `XaeroWorldMap` con il segno *(vecchia)*; il percorso è nel tooltip) e
preseleziona quella del server; il campo sotto accetta il percorso di un'altra cartella (per esempio di un'altra
istanza), e **Sfoglia…** la sceglie con la finestra di selezione del sistema (su Linux serve `zenity` o `kdialog`: se
mancano non si apre niente e resta il campo). Sotto il campo ci sono i database trovati nella cartella scelta, con la
loro grandezza. Durante l'import la finestra mostra l'avanzamento (si può chiudere:
l'import continua, e riaperta lo mostra) e alla fine il riepilogo per dimensione: celle scritte per stato, celle che
tEoE aveva già, chunk scartati. *Interrompi* e la disconnessione fermano l'import: quello già importato resta. I
database di XaeroPlus si leggono soltanto (si possono importare anche con XaeroPlus aperto sullo stesso mondo, ma i
chunk che aggiunge nel frattempo potrebbero mancare: per un import completo meglio a XaeroPlus spento).

**Backup** (sempre, prima di ogni import con qualcosa da importare): prima di scrivere, la mod copia la mappa di tEoE delle dimensioni
che l'import tocca in `teoe_map/<mondo>/backup/pre-import-<data>-<ora>/<dimensione>/` (`minecraft_overworld`,
`minecraft_the_nether`, `minecraft_the_end`). Per **tornare a prima dell'import**, a gioco chiuso: cancella la cartella
della dimensione in `teoe_map/<mondo>/` e mettici al suo posto quella del backup (con lo stesso nome). Il backup ha
solo i tile e `index.bin`: il registro del trail follower (`trail-log.bin`) della cartella attuale va copiato a parte
se lo vuoi tenere. Una cartella vuota nel backup vuol dire che quella dimensione non aveva dati. I backup non si
cancellano da soli.

### Navigazione

- **Raggio di arrivo con l'elytra** e **raggio di arrivo dei goal in OW e nell'End**: un goal è raggiunto quando la
  distanza orizzontale scende sotto il raggio (in blocchi).
- **Distanza tra le righe**: distanza tra le righe delle scansioni di un'area; conviene circa 2 × la render distance
  del server. *Carica l'area* nella vista Nether accoda nella coda del Nether le stesse righe dell'Overworld, volate
  con il pilota elytra: con un raggio di arrivo grande il bot cambia riga prima del bordo, quindi i bordi dell'area
  restano in parte non caricati. *Carica in OW le trail del Nether* stima la direzione delle trail della selezione e traccia una linea
  perpendicolare alla trail ogni questa distanza: ogni tratto di trail che una linea attraversa dà due goal agli estremi
  (una cella sola: un goal), presi dal più vicino. La direzione è una sola per selezione: dopo una curva stretta un
  tratto può correre parallelo alle linee e cadere tra due di esse. Senza una stima le linee sono orizzontali.
- **Stati delle trail del Nether**: i chunk del Nether con questi stati contano come trail da caricare in Overworld. Se
  non ne scegli nessuno si usano Vecchi e Vecchi (pre-1.12).
- **Esclusione del bordo delle trail**: i chunk di una trail del Nether entro questa distanza (passi in orizzontale o
  verticale) da un chunk nuovo non si percorrono, così il percorso resta sul cuore della trail. I bordi verso zone non
  viste restano. 0 = nessuna esclusione.
- **Riempi i buchi delle trail**: in *Carica in OW le trail del Nether*, prima dell'esclusione del bordo, i chunk mai
  visti dentro la zona esplorata prendono lo stato del chunk noto più vicino lungo la direzione delle trail (stimata da
  sola) e diventano vecchi o nuovi *presunti*. Il percorso li tratta come veri, ma non si salvano mai: si vedono sulla
  mappa finché l'azione è in coda. Selezione massima 4096×4096 chunk del Nether.
- **Raggio del riempimento dei buchi**: quanto arriva il riempimento, in chunk del Nether (1–64, default 14). Si
  riempiono le strisce mai viste larghe fino a circa il doppio del raggio, chiuse tra chunk noti; i buchi aperti verso
  il bordo della selezione restano. Più grande = buchi più larghi, ma calcolo più lento (al limite di 4096×4096 circa
  11 s con 14, 15 s con 64).
- **Salta le zone già caricate in OW** (spenta di default): in *Carica in OW le trail del Nether* il
  percorso non ripassa dove i dati della mod hanno già chunk dell'Overworld. Lungo ogni tratto si guarda un punto per
  chunk: un punto è già visto se è caricato almeno il 10% dei chunk entro metà della *distanza tra le righe*, così il
  percorso resta alla larga anche dalle strisce già volate che gli passano di fianco. Le parti già viste si tagliano e
  l'ordine si calcola sul resto, quindi se interrompi un tratto a metà e rifai la scansione il percorso riprende da dove
  finisce la zona caricata. Una parte già vista in mezzo a un tratto, più corta della *distanza tra le righe*, non
  taglia: ci passeresti comunque. Vale al momento della scansione, non durante il volo. Se è già caricato tutto, un
  messaggio in chat e niente in coda. Il limite di 20.000 goal vale dopo il taglio.

**Distanza rimanente** (sulla mappa aperta): la riga di stato della coda in esecuzione mostra quanti km mancano a
finirla, dal giocatore al goal corrente e poi di goal in goal fino all'ultimo (`Coda Nether: 3 azioni · 12,3 km · in
esecuzione`); il numero scende mentre voli. In pausa e in attesa la riga non ha i km. Passando sopra un goal di una
spirale, di *Carica l'area* o di una *Trail del Nether* il tooltip dice quanti km mancano a finire quell'azione
(`Mancano 12,3 km`, uguale su tutti i suoi goal; per l'azione in esecuzione conta anche il tratto dal giocatore). È
la linea retta tra i goal, in blocchi della dimensione della coda (nel Nether non si moltiplica per 8): il volo vero è
più lungo. Con il trail follower in coda la lunghezza della trail non si conosce e il numero è un minimo (`≥ 12,3 km`).
Con *Nascondi coordinate* la distanza resta.

**Tempo stimato** (sulla mappa aperta): dopo un paio di secondi di volo la riga di stato della coda in esecuzione ha
anche il tempo che manca a finirla (`Coda Nether: 3 azioni · 12,3 km · ~1 h 05 min · in esecuzione`). È la distanza
rimanente divisa per la velocità media verso il goal degli ultimi 10 secondi, misurata in gioco e non presa dalla
config: vale per ogni modalità di volo e per "guarda lì", e conta da sola deviazioni, attese dei chunk, fuochi e
setback (un tick fermo abbassa la velocità). Il numero è arrotondato al minuto (`< 1 min`, `12 min`, `1 h 05 min`,
`120 h` da 100 ore). In pausa, in attesa, subito dopo un portale o un respawn, o fermi, il tempo non c'è; col trail
follower è un minimo (`≥ 1 h 05 min`).

### Trail follower

*Segui la trail* (menu delle viste Overworld, Nether, End e overlay; non c'è un tasto) segue da solo una trail di
chunk vecchi: nel Nether con il pilota elytra, in Overworld e nell'End girando la visuale ("guarda lì", voli tu).
Si clicca nella vista della dimensione in cui sei: nell'End la vista End, in Overworld e nel Nether le viste
Overworld, Nether o l'overlay (altrimenti un messaggio in chat). Si accoda **in fondo** alla coda della tua
dimensione, anche se ci sono già altre azioni: il bot le esegue e poi segue la trail senza fermarsi in mezzo. Un solo follower per coda. Il primo goal è il punto cliccato (portato nella tua dimensione, al
centro del suo chunk): quando lo raggiungi il follower calcola il goal successivo, e lì devono esserci almeno tanti
chunk della trail quanti la *finestra della direzione*. Poi accoda un goal alla volta e, quando il goal è finito,
mette il successivo al suo posto senza fermarsi. Sulla mappa la freccia del goal punta nella direzione della trail
stimata quando il goal è stato calcolato (con *Skeleton* la direzione in cui vola il bot; per il punto cliccato, dal
giocatore al goal). Quando una previsione di
*Predictive* non trova trail nuova, il goal torna sull'ultimo chunk noto della trail e il bot ci si avvicina a metà
del raggio di arrivo prima di ripartire. Le opzioni stanno nella tendina *Trail follower* della categoria
Navigazione: si vedono quelle comuni (*Navigatore*, *Trail*, *Finestra della direzione*, *Dimensione del registro*) e
solo quelle del navigatore scelto (Frontier: i *pesi*; Predictive: anche *previsione* e *peso del salto*; Skeleton:
*distanza del goal* e *tolleranza della direzione*); cambiando il navigatore le voci cambiano subito. Le opzioni che
non si vedono tengono il loro valore (un testo non valido scritto lì si scarta e resta l'ultimo valore valido). Il
follower resta sempre l'ultima azione: accodarne un'altra dopo, *Salta* o *Annulla* lo fermano; la
pausa lo sospende. Se la trail finisce si disconnette, come *Finisci qui* (non con *Skeleton*, vedi sotto).

- **Navigatore**:
  - *Frontier*: fra i chunk della trail ai bordi di ciò che hai visto (la "frontiera") vola al migliore, cioè quello
    arrivato da poco, nella direzione della trail e lontano dai chunk nuovi. I goal sono vicini: la frontiera sta a una
    render distance davanti a te.
  - *Predictive* (default): sceglie il chunk della frontiera come Frontier, ma mette il goal oltre, di *previsione*
    blocchi, nei chunk non ancora caricati: lungo una media pesata tra la direzione della trail e il *salto* dal chunk
    scelto prima a quello di adesso (il *peso del salto*: 0,5 = metà e metà come il prototipo, 0 = solo la direzione
    della trail, 1 = solo il salto, che segue subito le curve ma è più nervoso). Se le due direzioni sono opposte il
    goal è il chunk della frontiera. Quando hai coperto il 60% della distanza calcola il goal successivo; se nel frattempo la trail non
    ha mostrato chunk nuovi torna sul chunk della frontiera.
  - *Skeleton*: guarda la forma della trail attorno a te (una finestra di 81 × 81 chunk): sceglie tra le uscite della
    trail verso i chunk mai visti quella che continua meglio il tuo volo degli ultimi ~2.500 blocchi, preferendo il
    centro della trail e le uscite appena arrivate, e mette il goal **sempre oltre la tua render distance** e oltre il
    raggio di arrivo (*distanza del goal* blocchi più in là, default 290: ~550 blocchi con un raggio di 250), in quella
    direzione. Due volte al secondo ricontrolla: se la direzione cambia di più della *tolleranza della direzione*
    (default 10°) o il goal si avvicina, ne mette uno nuovo (circa uno al secondo). Se sei fermo per 15 s prova per 12 s una direzione
    ruotata di 40° o 80°. **Non riconosce la fine della trail**: senza trail attorno prosegue dritto e non disconnette,
    quindi va fermato a mano. Non usa i pesi né la previsione; usa *Trail*, la *finestra della direzione* (solo per
    partire), il raggio di arrivo, la render distance e le sue due opzioni:
    - *Distanza del goal* (50–1000 blocchi, default 290): quanto oltre la render distance e il raggio di arrivo va il
      goal. Più lontano = meno goal nuovi e volo più dritto; più vicino = segue prima le curve, ma resta sempre fuori
      dalla render distance. Un cambio vale dal goal successivo, senza riavviare il follower.
    - *Tolleranza della direzione* (5–45 gradi, default 10): di quanto deve cambiare la direzione voluta perché il goal
      si rinnovi. Più alta = meno goal nuovi sulle trail dritte; più bassa = goal più frequenti, che seguono meglio le
      curve.
- **Trail**: *Vecchi + Vecchi (pre-1.12)* (il default in una config nuova: i due tipi sono la stessa trail e si evitano
  solo i chunk nuovi), oppure *Vecchi* (con i *caricati da poco*) o *Vecchi (pre-1.12)* da soli, e l'altro tipo si evita
  come i chunk nuovi.
- **Dimensione del registro**: il follower ricorda gli ultimi chunk ricevuti in ordine di arrivo, per stato e per
  dimensione (Overworld e Nether), anche su disco (`trail-log.bin` nella cartella della dimensione): dopo una chiusura
  del gioco riparte da dove era. Il registro è sempre attivo; cambiarne la dimensione vale al prossimo ingresso nel
  mondo. *Noto* per il follower vuol dire "nel registro", non nella mappa: ripassando su una trail già mappata la trail
  non sembra finita.
- **Finestra della direzione**: quanti degli ultimi chunk della trail servono a stimarne la direzione (asse con la
  "continuità per direzione" a passi di 5 gradi, come il riempimento dei buchi; verso dall'ordine di arrivo).
- **Pesi**: *recenza* (chunk della frontiera arrivati da poco), *direzione* (allineati con la trail), *penalità dei
  NEW* (lontano dai chunk nuovi e dall'altro tipo di old).
- Costanti: candidati fra 8 e 64 chunk da te (oltre, se non c'è altro, qualunque), goal finito al più tardi nel raggio
  di arrivo della coda; nel Nether, dopo 30 s senza avvicinarsi, il goal si abbandona e se ne sceglie un altro.

### Elytra

- **Motore dell'elytra**: chi vola le azioni del Nether. *tEoE Map* (default) è il pilota della mod, con tutte le
  opzioni qui sotto. *Baritone* fa volare il processo elytra di Baritone; si può scegliere solo se Baritone è nella
  cartella `mods` (per esempio quello di Meteor Client), altrimenti la voce è spenta. Se Baritone si toglie dopo averlo
  scelto, vola la mod. Il cambio vale dalla prossima partenza della navigazione: in volo si continua con il motore di
  prima, per cambiarlo si mette in pausa e si riprende. Con Baritone la mod gli passa a ogni goal la **previsione del
  terreno**, il **seme del Nether**, il **decollo automatico** (il salto da un bordo di Baritone), il **cambio
  dell'elytra** con la **durabilità minima**, i **fuochi minimi prima di atterrare**, l'**atterraggio d'emergenza** e il
  **risparmio dei fuochi**, e accetta i suoi termini dell'elytra; le altre impostazioni sono quelle di Baritone (si
  cambiano con i suoi comandi, `#set …`). Con Baritone non valgono la modalità di volo (Baritone vola sempre come
  *Legit*) e la sua velocità, la distanza dai chunk non caricati, *Togli e rimetti l'elytra ai setback*, le linee nel
  mondo della mod e `/teoemap elytra dump`: restano salvate e tornano a valere col pilota della mod. Restano uguali
  code, raggio di arrivo, pausa e ripresa (Baritone si ferma), *Finisci qui* e tempo stimato; dopo l'ultimo goal
  Baritone atterra da solo.
- **Modalità di volo**:
  - *Legit*: il volo di Baritone, che imita un giocatore con la planata e i fuochi d'artificio (adatto ai server con
    anticheat).
  - *Vanilla*: il pilota imposta direttamente la velocità verso il percorso, senza fuochi, alla velocità scelta;
    l'elytra resta aperta e si consuma.
  - *Packet*: come Vanilla, ma a ogni tick apre e chiude l'elytra con i pacchetti, così non si consuma.

  Gli anticheat si accorgono subito di Vanilla e Packet: vanno usate solo sui server senza controlli sul movimento.
- **Velocità** (Vanilla, Packet): il pilota si ferma in aria se i chunk davanti non sono ancora
  caricati, quindi più veloce del server non va. Con la **distanza dai chunk non caricati** (stesse modalità) non entra
  nei chunk a meno di quella distanza da un chunk non ancora caricato e lì aspetta in aria; 0 = si ferma solo prima dei
  chunk non caricati.
- **Previsione del terreno** e **seme del Nether**: il percorso elytra prevede il terreno dei chunk non ancora caricati
  con il generatore del Nether di prima della 1.16 e il seme (default quello di 2b2t, come in Baritone). Vale solo per
  il terreno vecchio: il terreno nuovo e gli scavi dei giocatori non si prevedono. Con un seme sbagliato la previsione
  è sbagliata: meglio spegnerla (le zone non caricate contano come aria).
- **Decollo automatico**: da terra il pilota sceglie una direzione libera (preferendo quella del percorso), salta, apre
  l'elytra all'apice del salto e usa un razzo; dalla lava apre l'elytra subito, dentro la lava (dall'acqua no). Spento:
  salti tu da un punto alto e il pilota apre l'elytra mentre cadi.
- **Togli e rimetti l'elytra ai setback** (spento di default): se il server blocca il volo rimandando indietro il
  giocatore per 5 secondi di fila, il pilota toglie l'elytra (il server chiude la planata), la rimette dopo un secondo e
  riparte verso il goal; se succede ancora lo rifà. In aria il giocatore cade per quel secondo (circa 14 blocchi) e il
  pilota riapre l'elytra in caduta. Serve uno slot libero nell'inventario: con l'inventario pieno non lo fa.
- **Atterraggio d'emergenza**: il pilota atterra da solo quando restano pochi fuochi o l'elytra è quasi rotta senza
  ricambio; poi la navigazione va in pausa.
- **Telecamera** (sempre libera): in volo il pilota gira il giocatore solo per il server e per il volo, e tu puoi
  guardarti intorno.
- **Linee nel mondo** (sempre visibili attraverso i blocchi): il tratto vicino del percorso è rosso, il punto mirato
  verde, la traiettoria simulata azzurra; con i comandi di debug attivi, senza volo, si vede l'anteprima di `/teoemap elytra path`. I raggi degli
  ostacoli (debug) sono verdi se liberi e blu se bloccati, e possono essere migliaia. Solo nel Nether.

### Old chunk caricati da poco (Nether)

Sempre attivo. Un chunk vecchio del Nether in cui, nei primi 3 secondi dopo il caricamento, arrivano fluidi che
scorrono in almeno 2 pacchetti del server è stato caricato da qualcuno per poco tempo: diventa *Vecchi (caricati da
poco)*, con un colore proprio, e di default non conta come trail. I fluidi entro 8 blocchi da te non contano (il flusso
puoi averlo causato tu).

### Costanti

Valori fissi, che non sono più opzioni: cache della mappa 128 MB di dati, 256 texture e 8 upload per frame; salvataggio
della mappa su disco ogni 30 s; screenshot di un'area fino a 32768 px per lato; distanza minima del pilota dai blocchi
0,2 (il valore di Baritone: prova prima il doppio, poi 0,2, e solo nei passaggi stretti nessun margine).

## Licenza

La mod è [CC0-1.0](LICENSE), tranne il package `com.teoe.map.elytra` (e i suoi sotto-package), sotto
**LGPL-3.0-or-later** ([`LICENSE-LGPL`](LICENSE-LGPL), che rimanda alla GPL-3.0 in [`COPYING`](COPYING)): è il codice
dell'elytra nel Nether derivato da [Baritone](https://github.com/cabaletta/baritone) (branch `1.21.4`, commit
`62297706`), modificato per la mod. Ogni file di quel package lo dice nell'intestazione; i sorgenti sono in questo
repository e nel `-sources.jar`. Altre note legali in `docs/GUIDE.md` §20.
