package asso.gestion.note;

import asso.gestion.note.NotesService.NotePageDto;
import asso.gestion.note.NotesService.NoteSectionDto;
import asso.gestion.note.NotesService.PagePayload;
import asso.gestion.note.NotesService.SectionPayload;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** API REST du bloc-notes partagé ({@code /api/notes}). */
@RestController
@RequestMapping("/api/notes")
public class NotesController {

    private final NotesService notes;

    public NotesController(NotesService notes) {
        this.notes = notes;
    }

    @GetMapping
    public List<NoteSectionDto> list() {
        return notes.listAll();
    }

    @PostMapping("/sections")
    public NoteSectionDto createSection(@RequestBody SectionPayload payload) {
        return notes.createSection(payload);
    }

    /** Glisser-déposer : nouvel ordre des sections, en une seule action de l'Historique. Qui : membres. */
    @PutMapping("/sections/order")
    public List<NoteSectionDto> reorderSections(@RequestBody NotesService.SectionOrderPayload payload) {
        return notes.reorderSections(payload);
    }

    @PutMapping("/sections/{id}")
    public NoteSectionDto updateSection(@PathVariable long id, @RequestBody SectionPayload payload) {
        return notes.updateSection(id, payload);
    }

    @DeleteMapping("/sections/{id}")
    public ResponseEntity<Void> deleteSection(@PathVariable long id) {
        notes.deleteSection(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/pages")
    public NotePageDto createPage(@RequestBody PagePayload payload) {
        return notes.createPage(payload);
    }

    /** Glisser-déposer : nouvel ordre (et niveau) des pages. Qui : membres. */
    @PutMapping("/pages/order")
    public List<NoteSectionDto> reorderPages(@RequestBody NotesService.PageOrderPayload payload) {
        return notes.reorderPages(payload);
    }

    @PutMapping("/pages/{id}")
    public NotePageDto updatePage(@PathVariable long id, @RequestBody PagePayload payload) {
        return notes.updatePage(id, payload);
    }

    @DeleteMapping("/pages/{id}")
    public ResponseEntity<Void> deletePage(@PathVariable long id) {
        notes.deletePage(id);
        return ResponseEntity.noContent().build();
    }
}
