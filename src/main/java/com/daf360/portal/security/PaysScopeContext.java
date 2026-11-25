package com.daf360.portal.security;

import java.util.List;
import java.util.Set;

/**
 * Les pays que l'appelant a le droit de voir, pour la durée d'une requête.
 *
 * <p>Jumeau volontaire de {@code com.daf360.rh.security.PaysScopeContext} : les deux
 * services ne partagent aucun code, et l'annuaire (ici) comme la liste des profils (rh)
 * doivent appliquer la même règle. Toute modification de l'un doit être portée sur l'autre.
 *
 * <p>Le portail est celui qui RÉSOUT le mode du rôle (OWN / LIST / ALL — V74) et l'émet
 * dans les revendications `paysScopeAll` + `paysIds` du jeton. Il se trouvait ne pas les
 * relire pour ses propres écrans : l'annuaire n'avait aucun filtre pays, et affichait le
 * personnel de toutes les entités à tout le monde.
 *
 * <p>Non résolu ⇒ permissif, comme dans rh-service : un jeton sans `paysId` viderait sinon
 * l'annuaire, ce qui est une panne plus visible qu'une fuite sur une donnée que toute
 * l'entreprise consulte de toute façon.
 */
public final class PaysScopeContext {

    /** Les permissions qui ouvrent la portée à tous les pays — voir rh-service TenantService. */
    private static final Set<String> GLOBAL_PERMISSIONS = Set.of("ADMIN_ROLES", "RH_SUPER_ADMIN");

    public record Scope(boolean all, Set<Long> paysIds) {

        public boolean unfiltered() {
            return all || paysIds == null || paysIds.isEmpty();
        }

        /** Jamais vide : SQL Server refuse un `IN ()`, et -1 ne correspond à aucun pays. */
        public List<Long> idsOrPlaceholder() {
            return unfiltered() ? List.of(-1L) : List.copyOf(paysIds);
        }
    }

    private PaysScopeContext() {}

    private static final ThreadLocal<Scope> HOLDER = new ThreadLocal<>();

    public static void set(Scope scope) { HOLDER.set(scope); }
    public static void clear()          { HOLDER.remove(); }

    /** La portée de la requête en cours, ou une portée ouverte si rien n'a été posé. */
    public static Scope current() {
        Scope scope = HOLDER.get();
        return scope != null ? scope : new Scope(true, Set.of());
    }

    /**
     * Les pays d'une LISTE, à partir des drapeaux de la barre (`paysId=179,53`), bornés au
     * périmètre du rôle — même contrat que `TenantService#resolvePaysList` côté RH :
     * {@code null} = aucun filtre (rôle « Tous les pays » sans drapeau) ; rien de demandé =
     * tout le périmètre ; sinon les pays demandés que le rôle permet (et s'il n'y en a aucun,
     * tout le périmètre — jamais « tout » par défaut).
     */
    public static java.util.List<Long> resolveList(java.util.Collection<Long> requested) {
        Scope scope = current();
        java.util.List<Long> asked = requested == null ? java.util.List.of()
                : requested.stream().filter(java.util.Objects::nonNull).filter(id -> id > 0)
                           .distinct().toList();
        if (asked.isEmpty()) {
            return scope.unfiltered() ? null : java.util.List.copyOf(new java.util.TreeSet<>(scope.paysIds()));
        }
        if (scope.unfiltered()) return asked;
        java.util.List<Long> allowed = asked.stream().filter(scope.paysIds()::contains).toList();
        return allowed.isEmpty() ? java.util.List.copyOf(new java.util.TreeSet<>(scope.paysIds())) : allowed;
    }

    public static boolean isGlobalPermission(String authority) {
        return GLOBAL_PERMISSIONS.contains(authority);
    }
}
