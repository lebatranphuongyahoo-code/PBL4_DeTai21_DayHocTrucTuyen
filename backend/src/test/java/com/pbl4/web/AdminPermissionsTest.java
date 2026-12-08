package com.pbl4.web;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdminPermissionsTest {
    @Test void adminManagesClassesWithoutReceivingMediaAccess() throws Exception {
        var db=new Database(Path.of("target","admin-"+UUID.randomUUID()+".db").toString());
        try {
            var auth=new AuthService(db);var rooms=new ClassroomService(db);var meetingSvc=new MeetingService(db);var activitySvc=new ActivityService(db);var adminSvc=new AdminService(db);
            for(String name:new String[]{"admin","teacher","teacher2","student","other"})auth.register(new AuthService.Registration(name,name,"Strong!23",null));
            db.setRole("admin","ADMIN");db.setRole("teacher","TEACHER");db.setRole("teacher2","TEACHER");
            var admin=db.findAccount("admin");var teacher=db.findAccount("teacher");var teacher2=db.findAccount("teacher2");var student=db.findAccount("student");var other=db.findAccount("other");
            long source=rooms.create(teacher,"Nguồn").id(),target=rooms.create(teacher,"Đích").id();
            rooms.add(teacher,source,"student");rooms.add(teacher,source,"other");
            assertEquals(2,adminSvc.adminClassrooms(admin).size());
            assertThrows(AuthService.Failure.class,()->meetingSvc.mediaAccess(admin,source));
            var moved=adminSvc.transferMember(admin,source,student.id(),target);assertEquals("student",moved);
            assertThrows(AuthService.Failure.class,()->rooms.detail(student,source));assertDoesNotThrow(()->rooms.detail(student,target));
            assertThrows(AuthService.Failure.class,()->adminSvc.assignOwner(admin,target,"student"));
            assertTrue(adminSvc.assignOwner(admin,target,"teacher2"));assertEquals("teacher2",adminSvc.adminDetail(admin,target).ownerUsername());
            rooms.archive(admin,source);assertThrows(AuthService.Failure.class,()->rooms.detail(other,source));
            assertEquals("ARCHIVED",adminSvc.adminDetail(admin,source).status());
            assertTrue(adminSvc.adminClassrooms(admin).stream().anyMatch(room->room.id()==source&&room.status().equals("ARCHIVED")));
            adminSvc.restore(admin,source);assertEquals("ACTIVE",adminSvc.adminDetail(admin,source).status());
            assertThrows(AuthService.Failure.class,()->adminSvc.restore(teacher,source));
            assertThrows(AuthService.Failure.class,()->adminSvc.adminClassrooms(teacher));
        } finally {db.close();}
    }
}
