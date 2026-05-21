# Post-Mortem Technique : Résolution des Bugs Critiques – Mai 2026

## 1. Résumé Exécutif
Ce document détaille l'analyse et la résolution de trois problèmes techniques majeurs ayant impacté la plateforme SaaS **SmartTijara** (agent de vente IA sur WhatsApp en Darija). 
Les incidents concernaient le backend (Spring Boot), le service d'intelligence artificielle (FastAPI/Gemini) et le tableau de bord (Next.js). Ces instabilités affectaient la fiabilité de l'IA, la persistance persistante des messages et l'expérience utilisateur temporelle. Tous les correctifs ont été déployés avec succès et validés par notre suite composée de 36 tests passants.

---

## 2. Analyse Détaillée des Incidents

### Incident 1 : Crash de l'IA - Erreur 400 INVALID_ARGUMENT (API Gemini)
**Description :** 
Lorsqu'un client interagissait avec l'agent, l'API de Google Gemini rejetait la requête envoyée par le Worker API en retournant un code d'erreur HTTP 400. Le système déclenchait en conséquence un message d'erreur automatisé côté WhatsApp : *"سمح ليا بزاف، وقع مشكل تقني..."*.

**Cause Racine (*Root Cause*) :**
L'API Gemini impose une structuration d'historique bipartite très stricte, n'acceptant que les rôles `user` (l'humain) et `model` (l'IA). L'application stockait l'historique dans Redis au travers de représentations liées au métier (`CUSTOMER`, `MERCHANT`, `AI`). En injectant la conversation brute vers Gemini, les entités non supportées provoquaient le rejet immédiat.

**Solution Apportée :**
Création d'un convertisseur de rôles (Role Mapper) dans `app/db.py` lors du chargement de l'historique Redis.

*Extrait Conceptuel (Python)* :
```python
# Dans RedisStore.get_history()
role_map = {
    "CUSTOMER": "user",
    "HUMAN": "user",
    "USER": "user",
    "AI": "model",
    "assistant": "model",
    "MERCHANT": "model"
}
# La conversion est interceptée avant la constitution du payload Gemini
```

### Incident 2 : Disparition des messages après rafraîchissement écran (F5)
**Description :**
Si les messages apparaissaient correctement en temps réel depuis le flux SSE, un rafraîchissement d'interface (F5) de la page de dashboard faisait disparaître ceux-ci. 

**Cause Racine (*Root Cause*) :**
Pour des raisons de scalabilité et de latence, les communications internes (ex: `PUT /api/internal/conversations/upsert`) esquivent la barrière d'authentification des tokens JWT. De ce fait, l'infrastructure de Spring Security affectait par défaut le `seller_id=ANONYMOUS`. 
Le composant `ConversationService` se servait de ce contexte réseau biaisé pour forger sa clé Redis cache, engouffrant ainsi la chronologie réelle des données au profit de la clé dégradée (ex: `history:null:numéro_téléphone`).

**Solution Apportée :**
Ignorer le contexte d'authentification sur les actions internes au profit des données certifiées en DB. `ConversationService.appendHistory()` récupère désormais la valeur racine de `conversation.getSellerId()`.

*Extrait Conceptuel (Java)* :
```java
// Extraction du référentiel source depuis l'objet entité
String actualSellerId = conversation.getSellerId(); 
redisHistoryManager.append(actualSellerId, message);
```

### Incident 3 : Duplication visuelle des messages UI (Optimistic UI)
**Description :**
Dès qu'un commerçant saisissait et postructurait un nouveau message, il apparaissait en double sur son interface Next.js et ne s'épurait qu'au rechargement de page.

**Cause Racine (*Root Cause*) :**
Pour minimiser la latence perçue, la conception intègre un modèle *Optimistic UI* injectant le message instantanément avec une étiquette temporaire, par exemple `temp-*`.
Quand la confirmation effective retombait via SSE API, l'algorithme comparait paresseusement l'enregistrement au tout dernier élément de la liste, ratant la fenêtre d'écrasement avec le `temp-*`.

**Solution Apportée :**
Le hook SSE opère une recherche profonde avec `.some()` pour évaluer l'existence dans toute l'archive chargée, se complétant par un nettoyage systématique des nœuds `temp-*` inutiles.

*Extrait Conceptuel (TypeScript / React)* :
```typescript
const isDuplicate = messages.some(msg => msg.id === incomingMessage.id);

if (!isDuplicate) {
    setMessages(prev => [
        // S'assurer de nettoyer explicitement l'état post-émission (Optimistic ID)
        ...prev.filter(m => !m.id.toString().startsWith('temp-')), 
        incomingMessage
    ]);
}
```

---

## 3. Démarche de Vérification et État de la Release
L'ensemble de ces correctifs a été fusionné. Notre cycle d'intégration continue a validé l'efficience des régressions :
- Validation des scénarios Gemini avec mapper (`PASS`).
- Persistance et persistance sur caches synchrones (`PASS`).
- **Conformité globale de la suite : 36 tests passants.**

## 4. Leçons Apprises (Prevention Measures)
1. **Contrats D'interface Tiers (IA)** : Toujours découpler la sémantique de l'historique métier (Merchant / Customer) des contrats stricts exigés par les LLMs. L'isolation via adaptateurs (Anti-Corruption Layer) prévient ces décalages.
2. **Prudence Contextuelle sur API Inter-services** : Les échanges inter-services (`/api/internal`) doivent ignorer l'hygiène de requêtes externes (contexte JWT, cookies) et puiser l'autorisation depuis le contexte Data Access (Entité BDD).
3. **Optimistic UI Data Integrity** : Il ne faut jamais omettre le nettoyage du state temporaire, ni borner l'exhaustivité de déduplication au bord de file de messages. Les IDs partagés Server/Client doivent gérer fermement leur propre transition de cycle de vie.
