# Dashboard clair — accents premium et menu fluide

## Direction retenue

Le vert pétrole de la référence utilisateur est conservé : fond de navigation `#0B2D39`, sélection `#174B52`, repères menthe `#70D9B4`. Les nouvelles couleurs concernent le contenu des pages. La mise en page et les traitements métier sont conservés.

| Usage | Couleur |
|---|---|
| Actions principales et focus | Vert pétrole `#176B70` (survol `#12565B`) |
| Commandes et graphique | Bleu `#2864CD` |
| Communication | Cyan profond `#086C80` |
| IA | Violet `#7C3EC8` |
| Attention et leads | Ambre `#A45C06` |
| Erreur et annulation | Rouge framboise `#C3344D` |
| Réussite et revenus | Vert `#16704D` |
| Fond / cartes | `#F5F7FC` / blanc |
| Texte principal / secondaire | `#202E49` / `#5B6780` |

Mise à jour après retour utilisateur : le vert pétrole redevient la couleur principale des actions et du focus, avec `#E6F2F1` pour les sélections. Le bleu reste secondaire.

Les accents restent localisés aux boutons, icônes, badges, courbes et petits repères des KPI. La palette est centralisée dans `app/commerce.css`, sous `.commerce-app`.

## Navigation mobile

Le panneau reste monté pour permettre la transition d’entrée et de sortie : déplacement de 280 ms, voile animé en opacité, sans flou animé. Le panneau fermé devient inerte immédiatement ; son masquage visuel attend la fin de la sortie. La transition peut s’inverser pendant des clics rapides.

Focus contenu dans le panneau, retour au bouton d’ouverture, fermeture avec Échap, clic extérieur, navigation et passage au format ordinateur. Le mode de réduction des animations est respecté. Aucune nouvelle dépendance.

## Vérification

- Contrôle navigateur à 833 et 390 px : mouvement interpolé dans les deux sens, clics rapides, clavier, changement de page, passage au format ordinateur et réduction des animations.
- Chromium confirme une transition de transformation accélérée sur une couche dédiée.
- Captures des cinq pages du dashboard, conversations et commandes aux largeurs 1440, 768 et 390 px : aucun contraste insuffisant détecté par l’audit tenant compte des transparences, aucun débordement de page ni erreur JavaScript.
- États vides, erreur, chargement, focus, validation et contenu arabe contrôlés. Tests existants de navigation, filtres et formulaires réussis.
- Limite : ces contrôles ciblés ne remplacent pas un audit exhaustif d’accessibilité. Les signalements génériques de transparence, zones défilantes et textes tronqués ont été comparés au rendu réel.

Les captures et résultats sont dans `output/visual-qa/vivid-navigation/`. La sauvegarde initiale de cette passe est `source-before.json`.

## Vérification technique

`npm run lint`, `npm run typecheck`, `npm run build` et `git diff --check` réussis. Le build final génère 13 pages statiques. Les avertissements existants de Next concernent les fichiers de verrouillage multiples et la dépréciation de `next lint`.

## Disponibilité locale

Docker Desktop a été relancé et le service `web-widget` reconstruit puis redémarré sur `localhost:3000`. Les contrôles de couleur, contraste, focus et fenêtre produit de la passe vert pétrole sont conservés dans `output/visual-qa/teal-primary/`.
