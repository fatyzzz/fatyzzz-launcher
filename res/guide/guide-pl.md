Patchbay Launcher instaluje i uruchamia Patchbay (BML) oraz pobiera mody, urządzenia i motywy do Bitwig Studio, bez Terminala. Porządkuje listy kategoriami i ulubionymi, pozwala wyłączać i odinstalowywać, dodaje nowe Źródła i ostrzega przed modami usuniętymi albo wycofanymi przez autorów.

To nieoficjalny projekt Mariusa R, niezwiązany z Bitwig GmbH ani z autorem Patchbay.

## Patchbay

W zakładce Patchbay instalujesz, aktualizujesz i przełączasz wersje Patchbay. Twoje mody i motywy przechodzą do nowej wersji same.

- **Przywróć mody Patchbay:** przycisk pojawia się, gdy brakuje któregoś modu, który przyszedł z Patchbay, np. po odinstalowaniu frameworka. Launcher pobiera tę samą wersję jeszcze raz i dokłada tylko brakujące mody, włączone. Niczego nie nadpisuje. Wymaga zamkniętego Bitwiga i okna Patchbay.
- **Pokazuj mody Patchbay w zakładce Mody:** przełącznik pod wyborem wersji. Domyślnie wyłączony, więc frameworki, które przyszły z Patchbay, nie zajmują miejsca na liście Modów. Włącz go, gdy chcesz je zobaczyć.

## Mody

W zakładce Mody wybierasz, instalujesz, aktualizujesz, wyłączasz i odinstalowujesz mody do Patchbay.

- **Panel boczny:** Wszystkie, Ulubione i każda kategoria z ikoną i liczbą modów. Kliknięcie filtruje listę. « zwija panel do samych ikon, » rozwija go z powrotem.
- **Ulubione:** kliknij gwiazdkę przy modzie. Ulubione są w kopii zapasowej ustawień.
- **Kategoria:** wynika z nazwy moda („Kategoria: Nazwa”). Mod bez kategorii z listy trafia do Other.
- **Pokaż:** Wszystkie, Zgodne, Zainstalowane, Aktualizacje, Niezgodne, Usunięte z repo i Spoza źródeł. Żeby pozbyć się wszystkich modów spoza źródeł naraz: Pokaż → Spoza źródeł, „Zaznacz wszystkie”, potem „Odinstaluj”.
- **ON i OFF** (klawisze z lampką na dolnym pasku, obok lampki połączenia): ON pokazuje tylko włączone mody, OFF tylko wyłączone, oba razem wszystkie zainstalowane, żaden wszystko. Działają razem z „Pokaż”, „Autor” i szukaniem, a Launcher pamięta wybór. Wciśnięty klawisz zapala swoją lampkę na pomarańczowo. Włączony mod ma na liście zieloną lampkę.
- **Autor:** pokazuje tylko mody jednego autora, tak jak autor wpisał się w modzie (`mod.json`). Gdy mod go nie podaje, autorem jest konto na GitHubie, z którego pochodzi źródło. Launcher pamięta wybór.
- **Instalacja:** zaznacz mody i kliknij „Zainstaluj zaznaczone”. „Zaznacz wszystkie” zaznacza mody do zainstalowania albo aktualizacji. Gdy na liście nie ma nic do zainstalowania (np. Pokaż → Spoza źródeł albo Usunięte z repo), zaznacza wszystkie zainstalowane, oprócz modów z Patchbay. Ptaszki zostają przy zmianie kategorii, Pokaż i Szukaj, więc możesz wybrać mody z kilku kategorii i zainstalować je razem.
- **Wyłącz / Włącz:** mod zostaje na dysku, Patchbay go nie ładuje. Postaw ptaszek przy jednym lub kilku i użyj przycisku pod listą.
- **Odinstaluj:** usuwa zaznaczone ptaszkiem mody z dysku, po potwierdzeniu. Launcher ostrzega, gdy inny włączony mod go potrzebuje.
- Przyciski „Wyłącz” i „Odinstaluj” są tylko pod listą. Są szare, dopóki przy żadnym modzie nie ma ptaszka.

Wyłączanie i odinstalowanie wymaga zamkniętego Bitwiga i okna Patchbay.

**Stany, które warto znać:**

| Stan | Co znaczy | Co zrobić |
| --- | --- | --- |
| z Patchbay | Mod przyszedł razem z Patchbay (frameworki: Actions and Menus, Browser, Themes, Nitro Devices i inne). Potrzebują go inne mody, urządzenia i motywy. | Zostaw. Aktualizuje się razem z Patchbay. Domyślnie ukryty: pokażesz go przełącznikiem w zakładce Patchbay. |
| usunięty | Autor usunął mod z repozytorium. Działa dalej, ale nie dostanie aktualizacji. | Zostaw albo odinstaluj. |
| wycofany | Autor wycofał mod z powodu problemów. Powód jest w szczegółach. Launcher raz zapyta, czy go wyłączyć. | Najlepiej wyłącz albo odinstaluj. |
| spoza źródeł | Żadne włączone źródło go nie oferuje: dodano go ręcznie albo jego repozytorium usunięto. | Zostaw albo odinstaluj. |
| niezgodny | Nie działa z Twoim Bitwigiem. | Poczekaj na nową wersję. |

## Urządzenia

Zakładka Urządzenia pobiera pliki urządzeń Bitwiga (.bwdevice, .bwmodulator, moduły Grid) i rejestruje je w Patchbay.

- **Wersja plików:** Launcher wybiera ją sam do Twojego Bitwiga. Możesz ją zmienić w polu po lewej u góry.
- **Pokaż:** Wszystkie, Nowe i Usunięte.
- **ON i OFF:** jak w Modach. ON pokazuje tylko pobrane (włączone) urządzenia, OFF tylko wyłączone. Żeby włączyć wszystkie wyłączone naraz: OFF, „Zaznacz wszystkie”, potem „Włącz”.
- **Autor:** pokazuje tylko urządzenia jednego autora, tak jak autor wpisał się w pliku urządzenia. Gdy plik go nie podaje, autorem jest konto na GitHubie źródła. Launcher pamięta wybór.
- **Panel boczny:** każdy typ ma swoją ikonę (Audio FX, Instrument, Note FX, Note generator, Modulator, Grid module). Gwiazdka dodaje do Ulubionych.
- **Pobierz:** zaznacz i kliknij „Pobierz zaznaczone”.
- **Wyłącz / Włącz:** plik zostaje na dysku z dopiskiem .off, a Bitwig go nie pokazuje. Przyciski są pod listą i działają na urządzeniach z ptaszkiem.
- **Odinstaluj:** usuwa plik z dysku.
- **usunięte / wycofane:** jak w Modach. Plik, którego repozytorium już nie ma, zostaje na liście, żeby dało się go odinstalować.

Zmiany wymagają zamkniętego Bitwiga.

## Pliki, których nie ma w repozytorium

Launcher pokazuje też mody i urządzenia, które masz na dysku, ale których żadne źródło już nie oferuje:

- **usunięty / usunięte:** autor usunął je z repozytorium;
- **spoza źródeł:** dodano je ręcznie albo źródło usunięto.

Działają dalej, ale nie dostaną aktualizacji. Jeśli ich nie chcesz:

**Mody**

1. Zamknij Bitwiga i okno Patchbay.
2. Pokaż → Usunięte z repo albo Spoza źródeł. Żeby wybrać tylko część, wpisz nazwę w Szukaj.
3. Postaw ptaszki albo kliknij „Zaznacz wszystkie”.
4. Kliknij „Odinstaluj” pod listą i potwierdź. Launcher wypisze, co usuwa, i ostrzeże, jeśli coś jest potrzebne innemu modowi.

Mody z Patchbay nie trafiają do tych widoków. Jeśli sam postawisz przy którymś ptaszek, Launcher ostrzeże przed usunięciem.

**Urządzenia**

1. Zamknij Bitwiga.
2. Sortuj po „Stan”: usunięte są na górze.
3. Postaw ptaszki i kliknij „Odinstaluj” pod listą.

## Źródła

Źródła to repozytoria GitHub, z których Launcher pobiera Patchbay, mody, urządzenia i motywy. Są trzy zakładki:

| Zakładka | Co pokazuje | Co możesz zrobić |
| --- | --- | --- |
| Aktywne | Źródła już dodane: wbudowane i Twoje. | Włączyć, wyłączyć, edytować, usunąć, dodać własne. |
| Lista źródeł | Repozytoria z listy polecanych i znalezione na GitHubie po temacie patchbay-mod, patchbay-devices albo patchbay-themes. Dodane już mają plakietkę „w aktywnych”. | Kliknąć repozytorium i dodać je do aktywnych. |
| Polecane | Repozytoria z listy arius77R/bitwig-mods-list, których jeszcze nie masz. Czerwona liczba to nowe. | Kliknąć repozytorium i dodać je do aktywnych. |

- **Karta repozytorium:** po kliknięciu widzisz autora, opis, co zawiera (np. „Mody: 7”), ostatnią zmianę, licencję i gwiazdki. „Dodaj do aktywnych” działa, gdy jest co pobrać. „Strona repozytorium” otwiera je na GitHubie.
- **Odśwież:** na każdej zakładce pobiera z GitHuba od nowa źródła, listę polecanych i wyszukiwanie po tematach, i sprawdza, czy repozytoria nadal istnieją. Zmiana na liście może pojawić się po kilku minutach.
- **nie istnieje:** czerwona plakietka przy źródle w Aktywnych, gdy jego repozytorium usunięto, ukryto albo zmieniło nazwę. Źródło nie znika samo. W „Edytuj” jest „Strona autora” i „Usuń źródło”.

GitHub pozwala na 60 zapytań na godzinę z jednego adresu. Gdy limit się skończy, Launcher pokazuje ostatnio pobrane dane i niczego nie oznacza jako usuniętego.

## Launcher, zgłoszenia i okno

- **Strona Launchera:** kliknij „Patchbay Launcher” w lewym górnym rogu. Zobaczysz swoją wersję, „Co nowego” i informacje o systemie. Gdy wyjdzie nowa wersja, jest tam przycisk „Aktualizuj”, a obok numeru wersji w górnym pasku napis „Nowa wersja”.
- **Informacje o systemie:** wersje Launchera, systemu, Javy, Bitwiga, Patchbay i lista modów, bez ścieżek i danych osobistych. „Kopiuj” kopiuje je do schowka.
- **Zgłoś problem** (dolny pasek): otwiera nowe zgłoszenie na GitHubie z już wpisanymi informacjami o systemie. Dopisz, co się stało i co miało się stać.
- **Ostrzeżenie o Bitwigu:** przed „Uruchom Patchbay” Launcher sprawdza, czy Patchbay obsługuje Twój Bitwig. Jeśli nie, pokazuje obsługiwane wersje i pyta: Anuluj albo Uruchom mimo to.
- **Okno:** przy pierwszym uruchomieniu dopasowuje się do ekranu, potem otwiera się tam i tak duże, jak było przy zamknięciu.
- **Lampka połączenia** (pod listą w Modach, Urządzeniach, Motywach i Źródłach): **Online** (bursztyn) – GitHub odpowiada; **Offline** (szara) – brak internetu, Launcher pokazuje zapamiętane listy; **Limit GitHuba** (czerwona) – GitHub wstrzymał zapytania (60 na godzinę), podpowiedź mówi, o której wróci. Kliknięcie sprawdza połączenie od razu i nie zużywa limitu.
- **Kwadraciki** (za ON i OFF): przy ładowaniu listy zapalają się po kolei na pomarańczowo; przy instalowaniu kilku modów albo urządzeń pokazują postęp, a obok liczbę (np. 3 / 8).

## Gdy coś się nie zgadza

1. **Odśwież:** w Modach, Urządzeniach, Motywach albo Źródłach. To zwykle wystarcza.
2. **Przywróć mody Patchbay** (zakładka Patchbay), gdy mody, urządzenia albo motywy przestały działać po odinstalowaniu czegoś.
3. **Wyczyść pamięć GitHub** (Ustawienia). To ostateczność, gdy po „Odśwież” Launcher dalej pokazuje mod, urządzenie albo motyw, którego w repozytorium już nie ma, nie widzi nowej wersji, która jest już na GitHubie, albo pokazuje błędy przy pobieraniu list. Usuwa zapamiętane listy i pobiera wszystko od nowa. Zainstalowane mody, urządzenia, motywy i ustawienia zostają. Zużywa część limitu GitHuba (60 zapytań na godzinę), więc nie używaj jej często. Nie usuwa plików spoza źródeł, do tego służy „Odinstaluj”.
4. **Zgłoś problem,** jeśli nic z tego nie pomogło.

- **Zabezpieczenia Windows blokują Launcher albo Patchbay:** to fałszywy alarm (programy nie są podpisane). Zabezpieczenia Windows → Ochrona przed wirusami i zagrożeniami → Historia ochrony → Akcje → Przywróć. Żeby się nie powtarzało, dodaj wykluczenie dla folderu `Patchbay Launcher` i `%LOCALAPPDATA%\PatchbayLauncher`. Szczegóły w README na GitHubie.

## Dla autorów modów, urządzeń i motywów

Pełne zasady są w [PUBLISHING](https://github.com/arius77R/patchbay-launcher/blob/main/docs/PUBLISHING.md). Najważniejsze:

1. **Jeden ZIP na mod** dla wszystkich systemów: `<mod-id>-<wersja>.zip` w wydaniu, oraz `<mod-id>/mod.json` w repozytorium.
2. **Nazwa moda zaczyna się od kategorii** ze stałej listy, np. „Arranger: Add Automation Points”.
3. **Temat repozytorium,** żeby Launcher je znalazł: ⚙ obok About → Topics → `patchbay-mod`, `patchbay-devices` albo `patchbay-themes`.
4. **Lista polecanych:** poproś o dopisanie repozytorium do [arius77R/bitwig-mods-list](https://github.com/arius77R/bitwig-mods-list) przez Issues albo Pull Request.
5. **Wycofanie z powodu problemów:** plik `withdrawn.json` w głównym folderze repozytorium, z `id` moda albo nazwą pliku urządzenia i powodem. Launcher pokaże „wycofany” i raz zapyta użytkownika, czy wyłączyć.
6. **Samo usunięcie** folderu `<mod-id>/` wystarczy, gdy mod po prostu kończy życie. Użytkownicy zobaczą „usunięty”.
