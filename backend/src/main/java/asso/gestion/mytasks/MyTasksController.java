package asso.gestion.mytasks;

import asso.gestion.mytasks.MyTasksService.MyTasksDto;
import org.springframework.web.bind.annotation.*;

/** « Mes tâches » (fenêtre à l'ouverture de l'application). Tous les membres de l'association. */
@RestController
@RequestMapping("/api/me")
public class MyTasksController {

    private final MyTasksService myTasks;

    public MyTasksController(MyTasksService myTasks) {
        this.myTasks = myTasks;
    }

    public record StartupPayload(Boolean enabled) {}

    /** Choix personnel : fenêtre « Mes tâches à venir » affichée ou non à l'ouverture de l'application. */
    @PutMapping("/tasks/startup")
    public MyTasksDto setStartup(@RequestBody StartupPayload payload) {
        if (payload == null || payload.enabled() == null) {
            throw new IllegalArgumentException("Choix manquant");
        }
        myTasks.updateStartupWindow(payload.enabled());
        return myTasks.myTasks();
    }

    /** Tâches non terminées de l'utilisateur courant (saison en cours). */
    @GetMapping("/tasks")
    public MyTasksDto tasks() {
        return myTasks.myTasks();
    }
}
