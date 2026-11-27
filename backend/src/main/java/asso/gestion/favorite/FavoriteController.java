package asso.gestion.favorite;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Favoris de la personne connectée. Sous {@code /api/me/} : préférence personnelle, permise en consultation seule
 * ({@code ReadOnlyModeFilter}) et refusée en « Vue comme une personne » ({@code ViewAsReadOnlyFilter}). Chaque
 * bascule rend les favoris à jour : l'interface n'a pas de seconde requête à faire.
 */
@RestController
@RequestMapping("/api/me/favorites")
public class FavoriteController {

    private final FavoriteService favorites;

    public FavoriteController(FavoriteService favorites) {
        this.favorites = favorites;
    }

    @GetMapping
    public FavoriteService.Favorites list() {
        return favorites.list();
    }

    @PutMapping("/{kind}/{id}")
    public FavoriteService.Favorites add(@PathVariable String kind, @PathVariable long id) {
        favorites.set(kind, id, true);
        return favorites.list();
    }

    @DeleteMapping("/{kind}/{id}")
    public FavoriteService.Favorites remove(@PathVariable String kind, @PathVariable long id) {
        favorites.set(kind, id, false);
        return favorites.list();
    }
}
