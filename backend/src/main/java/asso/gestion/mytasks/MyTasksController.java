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

    /** Tâches non terminées de l'utilisateur courant (saison en cours). */
    @GetMapping("/tasks")
    public MyTasksDto tasks() {
        return myTasks.myTasks();
    }
}
