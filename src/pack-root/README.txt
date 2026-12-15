ESTUDELY ARK
============

A free collection of useful knowledge that works with no internet: an encyclopedia,
health and first-aid books, water and food guides, repair manuals, maps of India,
school science, programming manuals, and an optional AI assistant that runs on your
own computer. Nothing in this folder needs the internet, now or later.

This pack is free. Please copy it and give it to anyone.

हिन्दी में शुरुआत
-----------------
पहले अपनी प्रति जाँचें (भाग 6)। हिन्दी में जाँच के लिए इस फ़ोल्डर में Windows पर
Command Prompt में Verify.bat --hi या Mac/Linux पर Terminal में sh Verify.sh --hi चलाएँ।
कुंजी का फ़िंगरप्रिंट पैक के बाहर किसी भरोसेमंद स्रोत से मिलाएँ।

Windows पर Start-Library.bat और Mac पर Start-Library.command पर डबल-क्लिक करें।
Linux पर इसी फ़ोल्डर में Terminal खोलकर sh Start-Library.sh चलाएँ।
ब्राउज़र में हिन्दी बटन दबाएँ। किताबों के नाम और खोज के शब्द अंग्रेज़ी में हैं।
ब्राउज़र अपने आप न खुले तो http://127.0.0.1:8471/START-HERE.html खोलें।
लाइब्रेरी बंद करने के लिए कमांड विंडो में Ctrl+C दबाएँ।
सिर्फ़ भरोसेमंद नेटवर्क पर --share इस्तेमाल करें। इससे पूरा फ़ोल्डर साझा होता है।


1. START HERE
-------------

Windows:       double-click  Start-Library.bat
Mac:           double-click  Start-Library.command
Linux:         in Terminal, in this folder, run   sh Start-Library.sh

A black window opens (leave it open) and your web browser shows the START-HERE page.
Search it, or pick a section. Keep the window open until you finish reading.
Press Ctrl+C in the window to stop the library. Closing a browser tab does not stop it.

If your browser does not open by itself, open this address in any browser:
    http://127.0.0.1:8471/START-HERE.html

Mac: the first time, macOS may say the program "cannot be opened". Right-click (or
Control-click) Start-Library.command, choose Open, then Open again.
If it still won't open (some torrent programs and USB drives drop the "can run" setting):
open Terminal, type  sh  and a space, drag Start-Library.sh into the Terminal window,
and press Enter. You can also run Start-AI.sh and Verify.sh this way. If the drive
blocks programs from running, copy the pack to a drive that allows them.

Windows: if a program is blocked, check your copy first (section 6).
If Windows asks about network access, allow private networks only when sharing.


2. SHARE THE LIBRARY WITH PHONES AND OTHER COMPUTERS ON THE SAME WI-FI
-----------------------------------------------------------------------

Use --share only on a trusted network. It makes the whole pack folder available
on all IPv4 interfaces without a password or encryption. Keep private files out of
this folder. Stop the launcher when you finish. The AI stays local by default.

Start the library in sharing mode:

Windows:  open a Command Prompt in this folder and run   Start-Library.bat --share
Mac/Linux: in Terminal, in this folder, run               sh Start-Library.sh --share

On Mac, allow incoming connections for kiwix-serve and miniserve if the firewall
asks and you want to share on this network.

The window and the start page show addresses like http://10.0.0.5:8471/START-HERE.html?lib=8470.
Use the address for the computer's Wi-Fi, including anything after the question mark.
Anyone on the same Wi-Fi or phone hotspot can type it into their browser. No internet
is needed, only the shared Wi-Fi.


3. WHAT IS IN EACH FOLDER
-------------------------

Core/01-General-Knowledge            Simple English Wikipedia (with pictures), CIA World Factbook
Core/02-Health-and-Sanitation        Hesperian health books (Where There Is No Doctor and more),
                                     medical encyclopedia, water, medicine and disaster guides
Core/03-Food-and-Growing             Food preparation and gardening
Core/04-Repair-and-Practical-Skills  Appropedia, knots, repair guides
Core/05-Maps                         India street maps for computers (Desktop-Map) and for
                                     Android phones (Android-Organic-Maps)
Core/06-Education-and-Books          Science simulations, maths, physics, chemistry
Core/07-Computing-and-Documentation  Programming manuals and Linux documentation
Extras/                              Optional large extras (iFixit repair guides, Energypedia)
AI/                                  Optional AI assistant (see section 5)
Shared-Readers/                      The programs that open everything, for every computer
                                     and for Android phones

You do not need every folder. Each one works on its own, together with Shared-Readers
and the files at the top of this folder.

Space guide (decimal GB, measured from the November 2026 v1 file list):
Core with readers and launchers: 13.53 GB. Extras: 4.37 GB. AI runner: 0.82 GB,
plus 6.15 GB for E4B or 7.15 GB for 12B, including the companion files.
Full v1 torrent payload: 32.02 GB, before padding and filesystem overhead.
Leave extra room. FAT32 cannot hold a single file of 4 GiB or more. Both AI
models have a file over that limit. Use exFAT or another large-file filesystem.

The .zim files are archives that need a reader. Start-Library is the easy way. You can
also install the Kiwix app from Shared-Readers/kiwix-app (computers) or
Shared-Readers/android (phones) and open the .zim files directly.


4. ANDROID PHONES
-----------------

Library: install Shared-Readers/android/org.kiwix.kiwixmobile.standalone-*.apk, then copy
the .zim files you want onto the phone and open them in the Kiwix app.
(Android asks you to allow installing apps from this source. That is expected.)

Maps with search and directions: install Shared-Readers/android/OrganicMaps-*.apk.
Open it once, then close it. Copy the folder
Core/05-Maps/Android-Organic-Maps/<number>/ onto the phone into
Android/data/app.organicmaps.web/files/ so that the <number> folder sits inside it.
Open Organic Maps again. India now works offline.
(On newer phones the phone's own file app may not be allowed into Android/data.
Connect the phone to a computer with a USB cable and copy the folder from the
computer instead.)


5. AI ASSISTANT (OPTIONAL)
--------------------------

Needs the AI/Runner-and-Instructions folder and one model folder (AI/Gemma-4-E4B is the
smaller one; AI/Gemma-4-12B is larger, slower, and needs a computer with more memory).

Windows:  double-click Start-AI.bat          (or "Start-AI.bat 12b" for the larger model,
                                              "Start-AI.bat e4b gpu" to try the graphics card)
Mac:      double-click Start-AI.command
Linux:    sh Start-AI.sh                    (or "sh Start-AI.sh 12b" for the larger model)
          To try a Vulkan-capable graphics card, run "sh Start-AI.sh gpu" for the
          smaller model or "sh Start-AI.sh 12b gpu" for the larger model. The launcher
          tries the CPU runner if the Vulkan runner is missing or exits with an error.

Wait until the window says the server is listening, then open http://127.0.0.1:8472
in your browser. On a computer with 8 GB of memory, close other programs first.
Answers come a few words per second on ordinary computers.

THE AI CAN BE WRONG. For health, medicine, water safety or anything dangerous, check the
books in Core/02-Health-and-Sanitation. Do not rely on the AI alone.


6. CHECK THAT YOUR COPY IS GENUINE AND UNDAMAGED
------------------------------------------------

Windows:  double-click Verify.bat
Mac:      double-click Verify.command, or in Terminal run   sh Verify.sh
Linux:    sh Verify.sh

It checks the signature on MANIFEST.tsv, then the size and SHA-256 of each listed
file you have. At least one listed file must pass. Files marked "UNLISTED" are
outside the signed manifest. Check their source before opening them.
"Not downloaded" means the containing folder is absent. "MISSING" means a file
is absent from a folder you have. Verify cannot know which files you selected:
check the list against your selections. Only the listed files present are checked.
If Verify says it could not check the signature, matching files only tell you that
they agree with the manifest included in the pack. The pack's authenticity is still
unconfirmed. Install or update the OpenSSH client and run Verify again.

The signature only proves something if the key fingerprint it prints matches the one
published outside this pack (on the project page, in the message you got the pack from,
or on a printed card). Someone who changes the pack can also change the key inside it.


7. NOTES FOR TORRENT USERS
--------------------------

You can choose which folders to download. Always include the files at the top level and
Shared-Readers.

Some torrent programs (for example Transmission) also create a ".pad" folder full of
empty files. It is only padding. You can delete it after the download finishes, but your
program will then show the torrent as incomplete. Leaving it keeps you seeding.

Please keep seeding if you can. Every seeder makes the pack harder to lose.


8. CREDITS
----------

Everything here was made by other people and projects and is shared for free.
See CREDITS.txt for who made what, and their licences.


9. TROUBLESHOOTING AND SETTINGS
-------------------------------

No page? Wait for the window to say the library is running, then paste the
printed address into your browser. If it reports a busy port, stop the other
library window or choose different ports. Phones need the same Wi-Fi or hotspot,
--share and firewall permission for both library programs. A guest network may
prevent devices from reaching each other.

Permission denied or program missing? Run the .sh file with sh on Mac/Linux.
Check that Shared-Readers is complete and the drive allows programs to run.
Check your antivirus quarantine history. Verify a fresh copy from a trusted
source instead of disabling protection.

Signature BAD, fingerprint mismatch or DAMAGED OR CHANGED? Stop using that copy.
Force a recheck in your torrent client against a trusted torrent, or replace
the damaged files from a trusted source. Run Verify again before opening them.

Set these environment variables before running a launcher. Use the same AI_PORT
for both launchers. To stop AI, press Ctrl+C in its own window.
  LIB_PORT    8470        Kiwix archives
  FILE_PORT   8471        catalogue, PDFs and map
  NO_BROWSER  unset       set to 1 to print the address without opening a browser
  AI_PORT     8472        chat server
  AI_HOST     127.0.0.1   keep this local; other addresses can expose chat to others
  AI_CTX      8192        context length in tokens; reduce if short of memory
  AI_THINK    off         set to on for slower reasoning

Example on Mac/Linux: FILE_PORT=8571 NO_BROWSER=1 sh Start-Library.sh
In Windows Command Prompt: type set FILE_PORT=8571 then run Start-Library.bat.
