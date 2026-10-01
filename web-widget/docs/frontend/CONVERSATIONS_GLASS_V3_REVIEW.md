# Conversations V3 — bulles compactes et réfraction du composer

## Demande et résultat

La nouvelle référence demande des bulles de conversation compactes, des heures intégrées et un verre réellement perceptible. Le thème clair et le vert pétrole sont conservés.

Skills utilisés : **Zettersten Skills / liquid-glass** et **liquid-glass-frontend**, avec les gates frontend-design-codex, ui-ux et fixing-motion-performance déjà appliqués au workspace.

Les bulles s’adaptent au contenu avec des coins de 22px, un intervalle réduit entre continuations et une queue SVG uniquement en fin de groupe. Chaque message montre son heure ; les textes brefs partagent une ligne avec les métadonnées. Les noms Client/Vous restent accessibles et masqués, et les messages IA ont un petit indicateur de 12px. Le contenu, le Markdown, les alignements et l’isolation arabe/latin restent intacts. Aucune coche de livraison ou de lecture n’est inventée.

## Matériau de verre

La version précédente employait un simple flou et une teinte trop opaque. `ComposerGlass` adapte la technique SDF de Zettersten : une carte de déplacement calculée aux dimensions du champ alimente un seul filtre SVG `feDisplacementMap` avec une intensité de −32. Ce filtre déplace l’échantillonnage de l’arrière-plan selon les canaux de la carte. Voir la [référence MDN de feDisplacementMap](https://developer.mozilla.org/en-US/docs/Web/SVG/Reference/Element/feDisplacementMap).

Le wrapper partagé `GlassSurface` reste transparent et sans filtre ; seule une couche décorative non interactive réfracte le fond. Le texte et le bouton sont au-dessus. La couche combine une teinte blanc/menthe plus transparente, un flou de 8px et un bord lumineux directionnel. Une touche mint/cyan statique en bas du chat donne une matière à travers le verre même sans messages derrière.

Le chemin de réfraction est activé pour le moteur Chromium vérifié. Les autres moteurs gardent une règle distincte de verre dépoli à 12px, plutôt que de dépendre de l’ignorance partielle d’une valeur CSS avec URL. Sans support du flou, le champ garde sa base opaque. Les préférences OS/app de transparence réduite et les couleurs forcées masquent la couche et le reflet. Le focus demeure visible. La carte n’est reconstruite que lors d’un changement de dimensions/rayon ou de préférence ; aucun effet ne tourne en continu.

La correction suivante retire la bordure habituelle et le contour vert au focus autour du composer. La légère ombre neutre s’accentue au focus ; la taille du champ et le bouton de 44px sont conservés. Les reflets restent des couches décoratives du matériau. Le mode système de couleurs forcées garde son contour de focus adapté.

Il s’agit d’une réfraction web effectivement rendue, sans prétendre reproduire l’ensemble du matériau adaptatif natif Apple.

## Vérifications

La suite ciblée passe **118/118 contrôles en développement** avant le retrait du contour, puis **120/120 sur la version finale servie à localhost:3000**, avec 11 relevés. Elle couvre les bulles et heures, le RTL et le texte long, les dimensions du filtre, le focus, le clavier, le champ multiligne, les changements de viewport, le suivi SSE, la consultation de l’historique et les fallbacks. La version finale a une bordure de 0px, aucun outline au focus ordinaire, et conserve les hauteurs 50px mobile / 54px desktop. Les resets des préférences OS/app conservent le brouillon et le focus.

Une comparaison raster du filtre à −32 avec le même filtre à zéro confirme que l’effet change les pixels du fond réel aux bords du composer : 846 pixels sur mobile et 501 sur desktop dans la version finale. Un motif de test séparé confirme aussi le déplacement. Le contraste du texte saisi est mesuré sur le raster échantillonné derrière le texte : au moins 10,71:1 sur le fond réel et 9,15:1 sur le motif testé. Ces résultats décrivent les scènes mesurées, pas tous les fonds possibles.

L’audit partagé garde ses signalements bruts documentés (labels accessibles cachés de 1×1px, troncatures voulues, défilement et limites du calcul des fonds alpha). Aucun signalement non classé ni erreur de contraste mesuré. Lint, typecheck et la suite métier existante `customer-workspace.browser.cjs` passent. La comparaison AST conserve **33 déclarations métier identiques** au snapshot précédant cette demande ; `page.tsx` change uniquement ses imports et le wrapper visuel du composer.

Les endpoints, états et messages des tests sont simulés. Les captures propres montrent les données de test. Les tests de viewport/media et du user-agent Safari se déroulent dans Chromium ; ils ne constituent pas un test Safari réel ou iPhone physique.

Artifacts : `output/visual-qa/conversations-glass-v3/` (captures, mesures, différence de pixels, audit, sources avant modification et empreintes de build).
