# Správce souborů

Vlastní správce souborů pro Android (Poco M6 Pro).

- Hlavní úložiště, SD karta, Stažené, kategorie (obrázky, videa, audio, dokumenty, aplikace)
- Poslední fotky a poslední soubory (30 dní), seskupené podle dnů
- Kopírování, přesun, přejmenování, sdílení, koš s obnovením
- **Trezor** – soubory zašifrované AES-256-GCM, odemykání PINem nebo otiskem prstu.
  Trezor je ve skryté složce `.TrezorSpravce` na úložišti, přežije přeinstalaci aplikace
  a dá se (zašifrovaný) zálohovat FolderSyncem na NAS.
- **Zamčené složky** v telefonu i na NAS – zašifruje se obsah, názvy i podsložky přímo na místě,
  odemyká se kódem nebo otiskem prstu. Podrž složku → „Zamknout složku“.
  Originály se mažou zvlášť, na potvrzení a po porovnání obsahu. Nenahrazuje zálohu.
  Na počítači se otevře souborem `ODEMKNOUT.html`, který v ní leží (Chrome, Edge, Firefox; jen čtení).
- **NAS přes SFTP** (Raspberry Pi + OpenMediaVault) – procházení, stahování, nahrávání, mazání

APK se sestaví automaticky po každé změně: záložka **Releases** → `SpravceSouboru.apk`.
